package com.bybobylab.guitar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.NativeAudioEngine;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.guitar.RigService.Slot;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetRepository;
import com.bybobylab.presets.PresetService;
import com.bybobylab.settings.SettingsService;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The live rig: which engine calls each kind of edit produces, coalescing, persistence, A/B, undo. */
class RigServiceTest {
    private static final String CLEAN = Preset.BUILT_IN_PREFIX + "clean-studio";
    /** Long enough that a burst of edits made by a test always lands inside one coalescing window. */
    private static final long DELAY = 150;

    /** A {@link NullAudioEngine} that also records the rig calls with their arguments and can report a problem. */
    private static final class Recorder implements InvocationHandler {
        final NullAudioEngine delegate = new NullAudioEngine("test engine");
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        volatile String rigResult = "";

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(delegate, args);
            switch (method.getName()) {
                case "setRig", "setCabinet" -> {
                    calls.add(method.getName());
                    return rigResult.isEmpty() ? result : rigResult;
                }
                case "setSlotParam", "setSlotEnabled", "setAmpEnabled", "setAmpModel", "setAmpParam" ->
                        calls.add(method.getName() + Arrays.toString(args).replace('[', '(').replace(']', ')').replace(", ", ","));
                default -> { }
            }
            return result;
        }
    }

    private final EngineDescription d = EngineDescription.bundled();
    @TempDir Path dir;
    private Database db;
    private AppExecutors executors;
    private EventBus events;
    private SettingsService settings;
    private PresetService presets;
    private final Recorder recorder = new Recorder();
    private AudioEngine engine;
    private RigService rig;
    private final List<RigService> opened = new ArrayList<>();

    @BeforeEach
    void start() {
        db = new Database(dir.resolve("bybobylab.db"));
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(PresetRepository.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        executors = new AppExecutors();
        events = new EventBus();
        presets = new PresetService(new PresetRepository(db), d, new ImpulseResponseStore(dir.resolve("impulse-responses")));
        engine = (AudioEngine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {AudioEngine.class}, recorder);
        rig = service(false);
    }

    @AfterEach
    void stop() {
        opened.forEach(RigService::close);
        executors.close();
        db.close();
    }

    private RigService service(boolean demo) {
        RigService s = new RigService(engine, executors, settings, events, presets, demo, DELAY, DELAY, 40);
        opened.add(s);
        assertTrue(s.awaitEngineIdle(5000));
        return s;
    }

    private void idle() { assertTrue(rig.awaitEngineIdle(5000), "the engine did not catch up"); }

    private int mark() {
        idle();
        return recorder.calls.size();
    }

    private List<String> since(int mark) {
        idle();
        synchronized (recorder.calls) {
            return new ArrayList<>(recorder.calls.subList(mark, recorder.calls.size()));
        }
    }

    private String sentRig() { return recorder.delegate.lastRig(); }

    private void emptyRig() { rig.load(RigModel.defaultRig(d), "Empty"); }

    // ------------------------------------------------------------------ start
    @Test
    void theFirstStartLoadsCleanStudioAndSendsItToTheEngine() {
        assertEquals("Clean Studio", rig.currentName());
        assertEquals(CLEAN, rig.currentPresetId());
        assertFalse(rig.isModified());
        assertFalse(rig.canUndo());
        assertTrue(rig.isLive());
        assertEquals(Slot.A, rig.activeSlot());
        assertEquals(List.of("setRig"), since(0));
        assertEquals(rig.current().toEngineJson(d), sentRig());
        assertEquals(presets.find(CLEAN).orElseThrow().rig().toEngineJson(d), sentRig());
        assertEquals(rig.current().toJson(), rig.slotRig(Slot.B).toJson(), "slot B starts as a copy of A");
    }

    @Test
    void demoModeStartsWithAPopulatedBoardOnAnEmptyDataFolderOnly() {
        RigService demo = service(true);
        assertEquals("Lead Sustain", demo.currentName());
        RigModel board = demo.current();
        assertTrue(board.pedals.stream().filter(p -> !p.post).count() >= 2);
        assertTrue(board.pedals.stream().filter(p -> p.post).count() >= 2);
        assertTrue(board.amp.enabled && board.cab.enabled);
        demo.loadPreset(Preset.BUILT_IN_PREFIX + "crunch");
        demo.close();
        assertEquals("Crunch", service(true).currentName(), "a stored rig wins over the demo preset");
    }

    // ------------------------------------------------------------------ which engine call for which edit
    @Test
    void parameterAndSwitchEditsUseTheImmediateEngineCalls() {
        String overdrive = rig.addPedal("overdrive");   // Clean Studio is compressor | reverb -> compressor, overdrive | reverb, delay
        String delay = rig.addPedal("delay");
        int mark = mark();
        AtomicInteger notified = new AtomicInteger();
        rig.addChangeListener(notified::incrementAndGet);
        rig.setPedalParam(overdrive, "drive", 7.5f);
        rig.setPedalEnabled(delay, false);
        rig.setAmpParam("gain", 8f);
        rig.setAmpModel("metal");
        rig.setAmpEnabled(false);
        assertEquals(List.of("setSlotParam(1,0,7.5)", "setSlotEnabled(3,false)", "setAmpParam(0,8.0)", "setAmpModel(" + d.amp().modelIndex("metal") + ")",
                "setAmpEnabled(false)"), since(mark));
        assertEquals(5, notified.get());
        RigModel now = rig.current();
        assertEquals(7.5f, now.pedals.get(1).params.get("drive"));
        assertFalse(now.pedals.get(3).enabled);
        assertEquals("metal", now.amp.model);
        assertEquals(8f, now.amp.params.get("gain"));
        assertFalse(now.amp.enabled);
        assertTrue(rig.isModified());

        // values are clamped and choices rounded before they reach the engine; nothing is sent when nothing changes
        mark = mark();
        String reverb = now.pedals.get(2).id;
        rig.setPedalParam(overdrive, "drive", 99f);
        rig.setPedalParam(overdrive, "drive", 10f);
        rig.setPedalParam(reverb, "type", 2.4f);
        rig.setPedalParam(reverb, "no-such-param", 1f);
        rig.setPedalParam("no-such-pedal", "drive", 1f);
        rig.setPedalEnabled(delay, false);
        rig.setAmpModel("metal");
        rig.setAmpModel("no-such-amp");
        rig.setAmpParam("gain", 8f);
        rig.setAmpParam("bright", 0.2f);         // a switch: Clean Studio has it on, 0.2 means off
        assertEquals(List.of("setSlotParam(1,0,10.0)", "setSlotParam(2,0,2.0)", "setAmpParam(" + d.amp().paramIndex("bright") + ",0.0)"), since(mark));

        mark = mark();
        rig.resetPedal(overdrive);
        assertEquals(List.of("setSlotParam(1,0,4.5)"), since(mark), "only the parameter that was off its default is sent");
        assertEquals(4.5f, rig.current().pedals.get(1).params.get("drive"));
    }

    @Test
    void structuralEditsRebuildTheEngineRigAndBurstsAreCoalesced() {
        emptyRig();
        int mark = mark();
        String fuzz = rig.addPedal("fuzz", false, 0);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) ids.add(rig.addPedal(i % 2 == 0 ? "chorus" : "phaser", true, -1));
        for (int i = 0; i < 6; i++) rig.movePedal(ids.get(0), true, i);          // a pedal dragged across the board step by step
        rig.movePedal(fuzz, true, 0);
        rig.removePedal(ids.get(7));
        String copy = rig.duplicatePedal(fuzz);
        rig.setPedalParam(fuzz, "fuzz", 9f);        // while the rebuild is pending the value travels inside setRig
        rig.setPedalEnabled(copy, false);
        rig.setAmpParam("gain", 1f);
        rig.editCabinet("level", c -> c.levelDb = -6f);
        assertEquals(List.of("setRig"), since(mark), "nineteen edits, one rebuild, and no call addressed to the outdated rig");
        assertEquals(rig.current().toEngineJson(d), sentRig());
        JsonNode slots = Json.parse(sentRig()).path("slots");
        assertEquals(9, slots.size());
        assertEquals("fuzz", slots.get(0).path("type").asText());
        assertTrue(slots.get(0).path("post").asBoolean());
        assertEquals(9.0, slots.get(0).path("params").get(0).asDouble());
        assertFalse(slots.get(1).path("enabled").asBoolean());
        assertEquals(-6.0, Json.parse(sentRig()).path("cab").path("levelDb").asDouble());

        // once the engine has the structure, edits are immediate again
        mark = mark();
        rig.setPedalParam(fuzz, "fuzz", 3f);
        assertEquals(List.of("setSlotParam(0,0,3.0)"), since(mark));

        // loading another rig is a rebuild as well
        mark = mark();
        rig.loadPreset(Preset.BUILT_IN_PREFIX + "modern-metal");
        assertEquals(List.of("setRig"), since(mark));
        assertEquals(presets.find(Preset.BUILT_IN_PREFIX + "modern-metal").orElseThrow().rig().toEngineJson(d), sentRig());
    }

    @Test
    void theBoardIsLimitedToTheEnginesSlotCount() {
        emptyRig();
        for (int i = 0; i < d.maxSlots(); i++) assertTrue(rig.addPedal("tremolo") != null);
        assertNull(rig.addPedal("tremolo"), "the board is full");
        assertNull(rig.duplicatePedal(rig.current().pedals.get(0).id));
        assertEquals(d.maxSlots(), rig.current().pedals.size());
        assertThrows(IllegalArgumentException.class, () -> rig.addPedal("no-such-effect"));
        idle();
        assertEquals(d.maxSlots(), Json.parse(sentRig()).path("slots").size());
    }

    @Test
    void cabinetEditsUseSetCabinetAndAreThrottled() {
        int mark = mark();
        for (int i = 1; i <= 25; i++) {
            float level = -i * 0.25f;
            rig.editCabinet("level", c -> c.levelDb = level);     // a knob being dragged
        }
        rig.editCabinet("microphone", c -> c.micType = "Ribbon");
        rig.editCabinet("model", c -> c.model = "4x12-british");
        assertEquals(List.of("setCabinet"), since(mark), "27 changes inside one throttle window reach the engine as one call");
        assertEquals(rig.current().cabinetEngineJson(d), recorder.delegate.lastCabinet());
        JsonNode cab = Json.parse(recorder.delegate.lastCabinet());
        assertEquals(-6.25, cab.path("levelDb").asDouble());
        assertEquals(2, cab.path("micType").asInt());
        assertEquals(d.cabinet().modelIndex("4x12-british"), cab.path("model").asInt());

        // invalid input is clamped or ignored, an unchanged cabinet sends nothing
        mark = mark();
        rig.editCabinet(null, c -> {
            c.model = "no-such-cabinet";
            c.micType = "Laser";
            c.levelDb = 99f;
            c.micPosition = -3f;
            c.micDistance = Float.NaN;
        });
        RigModel.Cabinet now = rig.current().cab;
        assertEquals("4x12-british", now.model);
        assertEquals("Ribbon", now.micType);
        assertEquals(12f, now.levelDb);
        assertEquals(0f, now.micPosition);
        assertEquals(0.3f, now.micDistance);
        assertEquals(List.of("setCabinet"), since(mark));
        mark = mark();
        rig.editCabinet(null, c -> c.levelDb = 12f);
        assertEquals(List.of(), since(mark));

        // switching the cabinet off and on is a cabinet call too
        rig.editCabinet(null, c -> c.enabled = false);
        assertEquals(List.of("setCabinet"), since(mark));
        assertFalse(Json.parse(recorder.delegate.lastCabinet()).path("enabled").asBoolean());
    }

    @Test
    void engineSlotIndexesFollowReordering() {
        emptyRig();
        String od = rig.addPedal("overdrive"), dist = rig.addPedal("distortion"), delay = rig.addPedal("delay"), reverb = rig.addPedal("reverb");
        assertEquals(List.of(0, 1, 2, 3), List.of(rig.engineSlotOf(od), rig.engineSlotOf(dist), rig.engineSlotOf(delay), rig.engineSlotOf(reverb)));
        assertTrue(rig.current().pedals.get(2).post && rig.current().pedals.get(3).post, "time effects are added after the amplifier");

        rig.movePedal(od, false, 1);          // distortion, overdrive | delay, reverb
        rig.movePedal(reverb, true, 0);       // distortion, overdrive | reverb, delay
        rig.movePedal(dist, true, -1);        // overdrive | reverb, delay, distortion
        assertEquals(List.of(0, 1, 2, 3), List.of(rig.engineSlotOf(od), rig.engineSlotOf(reverb), rig.engineSlotOf(delay), rig.engineSlotOf(dist)));
        int mark = mark();
        JsonNode slots = Json.parse(sentRig()).path("slots");
        assertEquals(List.of("overdrive", "reverb", "delay", "distortion"), List.of(slots.get(0).path("type").asText(), slots.get(1).path("type").asText(),
                slots.get(2).path("type").asText(), slots.get(3).path("type").asText()));
        assertEquals(List.of(false, true, true, true), List.of(slots.get(0).path("post").asBoolean(), slots.get(1).path("post").asBoolean(),
                slots.get(2).path("post").asBoolean(), slots.get(3).path("post").asBoolean()));

        // parameter calls address the pedal at its new position
        rig.setPedalParam(dist, "drive", 2f);
        rig.setPedalEnabled(od, false);
        rig.setPedalParam(delay, "feedback", 50f);
        assertEquals(List.of("setSlotParam(3,0,2.0)", "setSlotEnabled(0,false)", "setSlotParam(2,1,50.0)"), since(mark));

        // dropping a pedal where it already is changes nothing
        mark = mark();
        boolean couldUndo = rig.canUndo();
        RigModel before = rig.current();
        rig.movePedal(od, false, 0);
        rig.movePedal(delay, true, 1);
        rig.movePedal("no-such-pedal", true, 0);
        assertEquals(List.of(), since(mark));
        assertEquals(before.toJson(), rig.current().toJson());
        assertEquals(couldUndo, rig.canUndo());

        rig.removePedal(reverb);              // overdrive | delay, distortion
        assertEquals(List.of(0, 1, 2, -1, -1), List.of(rig.engineSlotOf(od), rig.engineSlotOf(delay), rig.engineSlotOf(dist), rig.engineSlotOf(reverb),
                rig.engineSlotOf("unknown")));
        rig.movePedal(delay, false, 0);       // delay, overdrive | distortion
        assertFalse(rig.current().pedals.get(0).post);
        assertEquals(List.of("delay", "overdrive", "distortion"), rig.current().pedals.stream().map(p -> p.type).toList());
        idle();
        assertEquals(rig.current().toEngineJson(d), sentRig());
    }

    // ------------------------------------------------------------------ persistence
    @Test
    void theRigItsNameAndBothSlotsAreRestoredOnTheNextStart() throws Exception {
        rig.loadPreset(Preset.BUILT_IN_PREFIX + "crunch");
        rig.setAmpParam("gain", 9.5f);
        rig.addPedal("phaser");
        rig.switchTo(Slot.B);
        rig.loadPreset(Preset.BUILT_IN_PREFIX + "modern-metal");
        RigModel a = rig.slotRig(Slot.A), b = rig.slotRig(Slot.B);
        rig.close();

        RigService again = service(false);
        assertEquals(Slot.B, again.activeSlot());
        assertEquals("Modern Metal", again.currentName());
        assertEquals(Preset.BUILT_IN_PREFIX + "modern-metal", again.currentPresetId());
        assertFalse(again.isModified());
        assertEquals("Crunch", again.slotName(Slot.A));
        assertEquals(a.toJson(), again.slotRig(Slot.A).toJson());
        assertEquals(b.toJson(), again.slotRig(Slot.B).toJson());
        assertEquals(b.toEngineJson(d), sentRig(), "the restored rig is sent to the engine");
        again.switchTo(Slot.A);
        assertTrue(again.isModified());
        assertEquals(9.5f, again.current().amp.params.get("gain"));
        assertFalse(again.canUndo(), "history is not kept across restarts");

        // edits are stored shortly afterwards without anybody asking
        again.setAmpParam("gain", 1.25f);
        long deadline = System.currentTimeMillis() + 5000;
        while (!settings.getString(RigService.SETTING_STATE, "").contains("1.25") && System.currentTimeMillis() < deadline) Thread.sleep(10);
        assertTrue(settings.getString(RigService.SETTING_STATE, "").contains("1.25"));
        again.close();

        // an unreadable stored rig falls back to the default preset instead of failing
        settings.put(RigService.SETTING_STATE, "{ this is not json");
        assertEquals("Clean Studio", service(false).currentName());
        settings.put(RigService.SETTING_STATE, "{\"A\":{\"rig\":{\"pedals\":[{\"type\":\"gone\"},{\"type\":\"fuzz\",\"params\":{\"fuzz\":50}}]},\"name\":\"Old\"}}");
        RigService repaired = service(false);
        assertEquals("Old", repaired.currentName());
        assertEquals(1, repaired.current().pedals.size());
        assertEquals(10f, repaired.current().pedals.get(0).params.get("fuzz"));
        assertEquals(List.of(), repaired.current().normalise(d));
    }

    @Test
    void theRigIsSentAgainWheneverTheAudioDeviceStarts() {
        rig.addPedal("wah");
        int mark = mark();
        events.publish(new AudioDeviceService.EngineStarted(AudioStatus.stopped()));
        assertEquals(List.of("setRig"), since(mark));
        assertEquals(rig.current().toEngineJson(d), sentRig());
        events.publish(new AudioDeviceService.EngineStarted(AudioStatus.stopped()));
        assertEquals(List.of("setRig", "setRig"), since(mark));
        rig.close();
        int closed = recorder.calls.size();
        events.publish(new AudioDeviceService.EngineStarted(AudioStatus.stopped()));
        rig.awaitEngineIdle(500);
        assertEquals(closed, recorder.calls.size(), "a closed service no longer talks to the engine");
    }

    // ------------------------------------------------------------------ A/B
    @Test
    void abCompareSwitchesInstantlyBetweenTwoRigs() {
        rig.loadPreset(Preset.BUILT_IN_PREFIX + "classic-rock");
        String boost = rig.current().pedals.get(0).id;
        assertEquals("Clean Studio", rig.slotName(Slot.B));
        int mark = mark();
        rig.copySlot(Slot.A, Slot.B);
        assertEquals(List.of(), since(mark), "copying onto the parked slot is not audible");
        assertEquals("Classic Rock", rig.slotName(Slot.B));
        assertEquals(rig.slotRig(Slot.A).toJson(), rig.slotRig(Slot.B).toJson());

        rig.switchTo(Slot.B);
        assertEquals(Slot.B, rig.activeSlot());
        assertEquals(List.of(), since(mark), "identical rigs: nothing to send");
        rig.setAmpParam("gain", 2f);
        rig.setPedalEnabled(boost, false);
        rig.editCabinet("level", c -> c.levelDb = -4f);
        assertTrue(rig.isModified());

        // same pedals in the same places: only the differences are sent, the rig is not rebuilt
        mark = mark();
        rig.toggleSlot();
        assertEquals(Slot.A, rig.activeSlot());
        assertFalse(rig.isModified(), "each slot has its own modified flag");
        assertEquals(List.of("setSlotEnabled(0,true)", "setAmpParam(0,6.5)", "setCabinet"), since(mark));
        assertEquals(0.0, Json.parse(recorder.delegate.lastCabinet()).path("levelDb").asDouble());
        mark = mark();
        rig.toggleSlot();
        assertEquals(List.of("setSlotEnabled(0,false)", "setAmpParam(0,2.0)", "setCabinet"), since(mark));
        assertEquals(2f, rig.current().amp.params.get("gain"));
        rig.switchTo(Slot.B);
        assertEquals(List.of("setSlotEnabled(0,false)", "setAmpParam(0,2.0)", "setCabinet"), since(mark), "switching to the active slot does nothing");

        // different pedals: one rebuild
        rig.addPedal("fuzz");
        mark = mark();
        rig.switchTo(Slot.A);
        assertEquals(List.of("setRig"), since(mark));
        assertEquals(rig.slotRig(Slot.A).toEngineJson(d), sentRig());

        // each slot has its own undo history
        assertTrue(rig.canUndo());
        rig.undo();
        assertEquals("Clean Studio", rig.currentName(), "A goes back to what it was before Classic Rock was loaded");
        rig.redo();
        assertEquals("Classic Rock", rig.currentName());
        assertEquals(4, rig.slotRig(Slot.B).pedals.size(), "B is untouched by A's history");

        // copying the parked slot onto the active one is audible and can be undone
        RigModel a = rig.current();
        mark = mark();
        rig.copySlot(Slot.B, Slot.A);
        assertEquals(List.of("setRig"), since(mark));
        assertEquals(rig.slotRig(Slot.B).toJson(), rig.current().toJson());
        assertTrue(rig.isModified());
        rig.undo();
        assertEquals(a.toJson(), rig.current().toJson());
        assertFalse(rig.isModified());
        rig.copySlot(Slot.A, Slot.A);
        assertEquals(a.toJson(), rig.current().toJson());
    }

    // ------------------------------------------------------------------ undo / redo
    @Test
    void undoAndRedoWalkThroughTheEdits() {
        emptyRig();
        RigModel empty = rig.current();
        String od = rig.addPedal("overdrive");
        for (int v = 1; v <= 8; v++) rig.setPedalParam(od, "drive", v);       // one sweep of a knob
        rig.setPedalParam(od, "tone", 2f);
        rig.setAmpModel("blues");
        rig.removePedal(od);
        RigModel last = rig.current();
        assertTrue(rig.canUndo());
        assertFalse(rig.canRedo());

        rig.undo();
        assertEquals(8f, rig.current().pedals.get(0).params.get("drive"));
        assertEquals(od, rig.current().pedals.get(0).id, "the pedal comes back as itself");
        assertEquals("blues", rig.current().amp.model);
        rig.undo();
        assertEquals("clean", rig.current().amp.model);
        int mark = mark();
        rig.undo();
        assertEquals(5.5f, rig.current().pedals.get(0).params.get("tone"));
        assertEquals(List.of("setSlotParam(0,1,5.5)"), since(mark), "undoing a knob move is a parameter call, not a rebuild");
        rig.undo();
        assertEquals(4.5f, rig.current().pedals.get(0).params.get("drive"), "the whole sweep is one step");
        mark = mark();
        rig.undo();
        assertTrue(rig.current().pedals.isEmpty());
        assertEquals(List.of("setRig"), since(mark));
        assertEquals(empty.toJson(), rig.current().toJson());

        for (int i = 0; i < 5; i++) {
            assertTrue(rig.canRedo());
            rig.redo();
        }
        assertFalse(rig.canRedo());
        assertEquals(last.toJson(), rig.current().toJson());
        idle();
        assertEquals(last.toEngineJson(d), sentRig());

        // a new edit discards what could have been redone
        rig.undo();
        rig.setAmpParam("mid", 1f);
        assertFalse(rig.canRedo());
        rig.redo();
        assertEquals(1f, rig.current().amp.params.get("mid"));

        // loading a preset can be undone, name and modified flag included
        rig.loadPreset(Preset.BUILT_IN_PREFIX + "bass-di");
        assertEquals("Bass DI", rig.currentName());
        assertFalse(rig.isModified());
        rig.undo();
        assertEquals("Empty", rig.currentName());
        assertTrue(rig.isModified());
        assertEquals(1f, rig.current().amp.params.get("mid"));
    }

    @Test
    void historyIsBounded() {
        emptyRig();
        String id = rig.addPedal("tremolo");
        for (int i = 0; i < AbstractRigTarget.HISTORY_LIMIT + 60; i++) rig.setPedalEnabled(id, i % 2 == 1);
        int steps = 0;
        while (rig.canUndo()) {
            rig.undo();
            steps++;
        }
        assertEquals(AbstractRigTarget.HISTORY_LIMIT, steps);
        assertEquals(1, rig.current().pedals.size(), "the oldest steps were dropped, so the pedal cannot be undone away");
    }

    // ------------------------------------------------------------------ presets
    @Test
    void presetsLoadStepAndStayLinkedToTheLibrary() {
        List<Preset> all = presets.all();
        assertFalse(rig.loadPreset("no-such-preset"));
        assertEquals("Clean Studio", rig.currentName());
        assertTrue(rig.nextPreset());
        assertEquals(all.get(1).name(), rig.currentName());
        assertTrue(rig.previousPreset());
        assertTrue(rig.previousPreset());
        assertEquals(all.get(all.size() - 1).name(), rig.currentName(), "stepping back from the first preset wraps to the last");
        assertTrue(rig.nextPreset());
        assertEquals("Clean Studio", rig.currentName());

        RigModel project = RigModel.defaultRig(d);
        project.pedals.add(RigModel.newPedal(d, "reverb"));
        project.pedals.add(RigModel.newPedal(d, "fuzz"));      // out of section order on purpose
        project.amp.params.put("gain", 77f);
        rig.load(project, "  From a project ");
        assertEquals("From a project", rig.currentName());
        assertEquals("", rig.currentPresetId());
        assertFalse(rig.isModified());
        assertEquals(List.of("fuzz", "reverb"), rig.current().pedals.stream().map(p -> p.type).toList(), "pre-amp pedals are listed first");
        assertEquals(10f, rig.current().amp.params.get("gain"), "loaded rigs are normalised");
        assertEquals(77f, project.amp.params.get("gain"), "the caller's rig is not modified");
        RigModel copy = rig.current();
        copy.amp.params.put("gain", 0f);
        assertEquals(10f, rig.current().amp.params.get("gain"), "current() hands out copies");
        assertTrue(rig.nextPreset());
        assertEquals("Clean Studio", rig.currentName(), "from an unsaved rig, next starts at the first preset");

        // save as: the live rig takes over the new preset's identity; later renames and a delete are followed
        rig.setAmpParam("gain", 4f);
        AtomicInteger notified = new AtomicInteger();
        rig.addChangeListener(notified::incrementAndGet);
        Preset mine = presets.create("Mine", "Clean", "", List.of(), rig.current());
        rig.markSaved(mine.id(), mine.name());
        assertEquals("Mine", rig.currentName());
        assertEquals(mine.id(), rig.currentPresetId());
        assertFalse(rig.isModified());
        assertEquals(1, notified.get());
        presets.rename(mine.id(), "Mine, renamed");
        assertEquals("Mine, renamed", rig.currentName());
        assertFalse(rig.isModified());
        rig.copySlot(Slot.A, Slot.B);
        presets.delete(mine.id());
        assertEquals("", rig.currentPresetId());
        assertEquals("Mine, renamed", rig.currentName());
        assertTrue(rig.isModified(), "a rig whose preset was deleted exists only here");
        rig.switchTo(Slot.B);
        assertEquals("", rig.currentPresetId(), "the parked slot followed the deletion too");
        assertTrue(notified.get() >= 4);
    }

    // ------------------------------------------------------------------ engine problems
    @Test
    void engineWarningsReachTheListeners() {
        List<String> notices = Collections.synchronizedList(new ArrayList<>());
        rig.addNoticeListener(notices::add);
        assertEquals("", rig.cabinetProblem());
        recorder.rigResult = "Could not open the file";
        rig.editCabinet(null, c -> c.irPath = "C:\\nowhere\\Missing Cab.wav");
        idle();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).contains("Missing Cab.wav") && notices.get(0).contains("Could not open the file"), notices.get(0));
        assertEquals("Could not open the file", rig.cabinetProblem());

        rig.resend();            // the whole rig: the engine falls back to the built-in cabinet and says so
        idle();
        assertEquals(2, notices.size());
        assertTrue(notices.get(1).contains("built-in cabinet"), notices.get(1));

        recorder.rigResult = "";
        AtomicInteger notified = new AtomicInteger();
        rig.addChangeListener(notified::incrementAndGet);
        rig.editCabinet(null, c -> c.irPath = "");
        idle();
        assertEquals("", rig.cabinetProblem());
        assertEquals(2, notices.size());
        assertEquals(2, notified.get(), "one notification for the edit, one when the problem is gone");
    }

    // ------------------------------------------------------------------ detached target
    @Test
    void aDetachedTargetEditsOnlyItsModel() {
        RigModel source = presets.find(Preset.BUILT_IN_PREFIX + "warm-blues").orElseThrow().rig();
        String sourceJson = source.toJson();
        int mark = mark();
        DetachedRigTarget target = new DetachedRigTarget(d, source);
        AtomicInteger notified = new AtomicInteger();
        Runnable unsubscribe = target.addChangeListener(notified::incrementAndGet);
        assertFalse(target.isLive());
        String chorus = target.addPedal("chorus", true, 0);
        target.setPedalParam(chorus, "rate", 3f);
        target.setAmpModel("metal");
        target.editCabinet("level", c -> c.levelDb = 5f);
        target.movePedal(chorus, false, 0);
        assertEquals(-1, target.engineSlotOf(chorus));
        assertEquals(5, notified.get());
        RigModel edited = target.rig();
        assertEquals("chorus", edited.pedals.get(0).type);
        assertFalse(edited.pedals.get(0).post);
        assertEquals(3f, edited.pedals.get(0).params.get("rate"));
        assertEquals("metal", edited.amp.model);
        assertEquals(5f, edited.cab.levelDb);
        assertEquals(List.of(), edited.normalise(d));
        assertEquals(sourceJson, source.toJson(), "the rig that was passed in is never modified");
        assertEquals(List.of(), since(mark), "no engine call");
        assertEquals("Clean Studio", rig.currentName(), "the live rig is untouched");
        assertNotEquals(edited.toJson(), rig.current().toJson());

        while (target.canUndo()) target.undo();
        assertEquals(sourceJson, target.rig().toJson());
        target.redo();
        assertEquals(3, target.rig().pedals.size());
        target.replace(RigModel.defaultRig(d));
        assertTrue(target.rig().pedals.isEmpty());
        target.undo();
        assertEquals(3, target.rig().pedals.size());
        unsubscribe.run();
        int before = notified.get();
        target.setAmpEnabled(false);
        assertEquals(before, notified.get());
        assertTrue(new DetachedRigTarget(d, null).rig().pedals.isEmpty(), "no rig means the default rig");
    }

    // ------------------------------------------------------------------ the real engine
    @Test
    void theRealEngineAcceptsEveryPresetThroughTheService() {
        assumeTrue(NativeLibrary.load(), "native library not built");
        NativeAudioEngine real = new NativeAudioEngine();
        PresetService realPresets = new PresetService(new PresetRepository(db), real.description(), new ImpulseResponseStore(dir.resolve("real-irs")));
        settings.remove(RigService.SETTING_STATE);
        RigService live = new RigService(real, executors, settings, events, realPresets, false, 5, 5, 40);
        opened.add(live);
        List<String> notices = Collections.synchronizedList(new ArrayList<>());
        live.addNoticeListener(notices::add);
        for (Preset p : realPresets.all()) {
            assertTrue(live.loadPreset(p.id()));
            String first = live.current().pedals.get(0).id;
            live.setPedalEnabled(first, false);
            live.setAmpParam("gain", 6f);
            live.editCabinet("level", c -> c.levelDb = -2f);
            assertTrue(live.awaitEngineIdle(10000), p.name());
        }
        live.undo();
        live.toggleSlot();
        assertTrue(live.awaitEngineIdle(10000));
        assertEquals(List.of(), notices);
        assertEquals("", live.cabinetProblem());
    }
}
