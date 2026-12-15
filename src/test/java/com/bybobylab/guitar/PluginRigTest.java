package com.bybobylab.guitar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.PluginInfo;
import com.bybobylab.audio.AudioTypes.PluginInstanceStatus;
import com.bybobylab.audio.AudioTypes.PluginLoadResult;
import com.bybobylab.audio.AudioTypes.PluginScan;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.guitar.RigService.Slot;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.presets.PresetRepository;
import com.bybobylab.presets.PresetService;
import com.bybobylab.settings.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** VST3 plugin pedals in the live rig, against an engine whose plugin host is faked. */
class PluginRigTest {
    /** A {@link NullAudioEngine} with a fake plugin host: instances are names in a map, their settings strings. */
    private static final class FakeHost implements InvocationHandler {
        final NullAudioEngine delegate = new NullAudioEngine("test engine");
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final Map<String, String> state = new ConcurrentHashMap<>();
        final Map<String, Long> changes = new ConcurrentHashMap<>();

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "pluginHostingAvailable" -> {
                    return true;
                }
                case "pluginLoad" -> {
                    String id = (String) args[0], s = (String) args[3];
                    calls.add("load " + id + " " + s);
                    state.put(id, s.isEmpty() ? "defaults" : s);
                    changes.putIfAbsent(id, 0L);
                    return new PluginLoadResult(true, "", "Fake Amp", "Fake Co", (String) args[2], 0, true, "");
                }
                case "pluginUnload" -> {
                    calls.add("unload " + args[0]);
                    state.remove((String) args[0]);
                    changes.remove((String) args[0]);
                    return null;
                }
                case "pluginSetState" -> {
                    calls.add("setState " + args[0] + " " + args[1]);
                    state.put((String) args[0], (String) args[1]);
                    return "";
                }
                case "pluginGetState" -> {
                    return state.getOrDefault((String) args[0], "");
                }
                case "pluginStatus" -> {
                    List<PluginInstanceStatus> list = new ArrayList<>();
                    changes.forEach((id, n) -> list.add(new PluginInstanceStatus(id, "Fake Amp", "Fake Co", "", "", 0, false, n, true)));
                    return list;
                }
                case "pluginShowEditor" -> {
                    calls.add("show " + args[0]);
                    return "";
                }
                case "pluginScan" -> {
                    return new PluginScan(List.of(new PluginInfo("C:\\VST3\\Fake.vst3", "Fake Amp", "Fake Co", "1.0", "ABC", "Fx|Guitar")), List.of(), "");
                }
                case "setRig" -> calls.add("setRig");
                default -> { }
            }
            return method.invoke(delegate, args);
        }

        /** The user turns a knob in the plugin's own window. */
        void editInWindow(String id, String newState) {
            state.put(id, newState);
            changes.merge(id, 1L, Long::sum);
        }

        List<String> callsStartingWith(String prefix) {
            synchronized (calls) {
                return calls.stream().filter(c -> c.startsWith(prefix)).toList();
            }
        }
    }

    private final EngineDescription d = EngineDescription.bundled();
    @TempDir Path dir;
    private Database db;
    private AppExecutors executors;
    private SettingsService settings;
    private final FakeHost host = new FakeHost();
    private AudioEngine engine;
    private RigService rig;
    private Path pluginFile;
    private final List<String> notices = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        db = new Database(dir.resolve("bybobylab.db"));
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(PresetRepository.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        executors = new AppExecutors();
        PresetService presets = new PresetService(new PresetRepository(db), d, new ImpulseResponseStore(dir.resolve("irs")));
        engine = (AudioEngine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {AudioEngine.class}, host);
        rig = new RigService(engine, executors, settings, new EventBus(), presets, false, 20, 20, 40);
        rig.addNoticeListener(notices::add);
        assertTrue(rig.awaitEngineIdle(5000));
        rig.load(RigModel.defaultRig(d), "Empty");
        pluginFile = Files.writeString(dir.resolve("Fake Amp.vst3"), "not really a plugin");
        idle();
    }

    @AfterEach
    void stop() {
        rig.close();
        executors.close();
        db.close();
    }

    private void idle() { assertTrue(rig.awaitEngineIdle(5000), "the engine did not catch up"); }

    private static void waitFor(BooleanSupplier condition, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("timed out waiting until " + what);
            Thread.sleep(20);
        }
    }

    private RigModel.PluginRef ref() {
        RigModel.PluginRef r = new RigModel.PluginRef();
        r.path = pluginFile.toString();
        r.classId = "ABC";
        r.name = "Fake Amp";
        r.vendor = "Fake Co";
        return r;
    }

    private String pluginState(String pedalId) {
        return rig.current().pedals.stream().filter(p -> p.id.equals(pedalId)).findFirst().map(p -> p.plugin.state).orElse(null);
    }

    @Test
    void aPluginPedalIsLoadedBeforeTheRigIsSentAndTheRigRefersToItByPedalId() {
        assertTrue(rig.supportsPlugins());
        String id = rig.addPluginPedal(ref(), false, -1);
        assertNotNull(id);
        idle();
        List<String> calls = new ArrayList<>(host.calls);
        int load = calls.indexOf("load " + id + " "), send = calls.lastIndexOf("setRig");
        assertTrue(load >= 0 && send > load, calls.toString());
        JsonNode slot = Json.parse(host.delegate.lastRig()).path("slots").get(0);
        assertEquals("plugin", slot.path("type").asText());
        assertEquals(id, slot.path("instance").asText());
        assertFalse(slot.has("params"));
        assertEquals("Fake Amp", rig.current().pedals.get(0).displayName(d));
    }

    @Test
    void settingsChangedInThePluginWindowReachTheRigAndFollowABCompare() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        idle();
        rig.markSaved("", "Saved");
        host.editInWindow(id, "S1");
        waitFor(() -> "S1".equals(pluginState(id)), "the rig holds the plugin's new settings");
        assertTrue(rig.isModified());
        assertEquals(List.of(), host.callsStartingWith("setState"), "settings read from the plugin are not sent back to it");

        rig.copySlot(Slot.A, Slot.B);
        rig.switchTo(Slot.B);
        idle();
        host.editInWindow(id, "S2");
        waitFor(() -> "S2".equals(pluginState(id)), "slot B holds its own settings");
        rig.switchTo(Slot.A);
        idle();
        assertEquals("S1", pluginState(id));
        assertTrue(host.calls.contains("setState " + id + " S1"), host.calls.toString());
        assertEquals("S1", host.state.get(id));
    }

    @Test
    void removingThePedalClosesThePluginAndUndoBringsItBackWithItsSettings() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        idle();
        host.editInWindow(id, "S1");
        waitFor(() -> "S1".equals(pluginState(id)), "the settings were read");
        rig.removePedal(id);
        idle();
        assertTrue(host.calls.contains("unload " + id), host.calls.toString());
        rig.undo();
        idle();
        assertTrue(host.calls.contains("load " + id + " S1"), host.calls.toString());
        assertEquals("S1", host.state.get(id));
    }

    @Test
    void undoOfAnotherEditKeepsWhatWasSetInThePlugin() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        idle();
        rig.setAmpEnabled(false);
        host.editInWindow(id, "S1");
        waitFor(() -> "S1".equals(pluginState(id)), "the settings were read");
        rig.undo();  // the amplifier comes back on; the plugin keeps its settings
        idle();
        assertTrue(rig.current().amp.enabled);
        assertEquals("S1", pluginState(id));
        assertEquals("S1", host.state.get(id));
    }

    @Test
    void closingKeepsTheLastPluginEditsAndClosesThePlugins() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        idle();
        host.editInWindow(id, "LAST");
        rig.close();
        assertTrue(host.calls.contains("unload " + id), host.calls.toString());
        assertTrue(settings.getString(RigService.SETTING_STATE, "").contains("LAST"), "the stored rig has the plugin's last settings");
    }

    @Test
    void aPluginThatIsNoLongerInstalledIsReportedAndNotLoaded() throws Exception {
        RigModel.PluginRef gone = ref();
        gone.path = dir.resolve("Uninstalled.vst3").toString();
        String id = rig.addPluginPedal(gone, false, -1);
        idle();
        assertTrue(host.callsStartingWith("load").isEmpty());
        assertTrue(notices.stream().anyMatch(n -> n.contains("not installed")), notices.toString());
        rig.openPluginWindow(id);
        // opening its window repeats why the plugin is not running
        waitFor(() -> notices.stream().filter(n -> n.contains("not installed")).count() >= 2, "opening its window says why it cannot");
        assertTrue(rig.pluginProblem(id).contains("not installed"), rig.pluginProblem(id));
    }

    @Test
    void theWindowOpensOnceTheNewPedalIsLoaded() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        rig.openPluginWindow(id);  // right away, as the board does after adding it
        waitFor(() -> host.calls.contains("show " + id), "the window was opened");
        assertTrue(host.calls.indexOf("load " + id + " ") < host.calls.indexOf("show " + id));
    }

    @Test
    void aPluginThatCrashedTheProgramIsSwitchedOffAtTheNextStartAndCanBeTriedAgain() throws Exception {
        String id = rig.addPluginPedal(ref(), false, -1);
        idle();
        rig.persistNow();
        rig.close();

        // the previous run died while this plugin was starting: the guard's marker is still there
        Path marker = dir.resolve("plugin-guard.json");
        Files.writeString(marker, "{\"path\":" + Json.MAPPER.writeValueAsString(pluginFile.toString())
                + ",\"classId\":\"ABC\",\"name\":\"Fake Amp\",\"when\":\"2026-12-05 15:45\",\"during\":\"starting\"}");
        host.calls.clear();
        PluginGuard guard = new PluginGuard(marker, settings);
        assertFalse(Files.exists(marker));
        assertTrue(guard.crashedAtLastRun().isPresent());
        assertTrue(guard.isBlocked(pluginFile.toString(), "ABC"));

        PresetService presets = new PresetService(new PresetRepository(db), d, new ImpulseResponseStore(dir.resolve("irs")));
        RigService restarted = new RigService(engine, executors, settings, new EventBus(), presets, false, 20, 20, 40, guard);
        try {
            assertTrue(restarted.awaitEngineIdle(5000));
            assertTrue(host.callsStartingWith("load").isEmpty(), "a blocked plugin is not loaded: " + host.calls);
            assertTrue(restarted.pluginProblem(id).contains("crashed Byboby-lab"), restarted.pluginProblem(id));
            List<String> told = new CopyOnWriteArrayList<>();
            restarted.addNoticeListener(told::add);  // the start-up message waits for the first listener (the GUITAR page)
            assertTrue(told.stream().anyMatch(t -> t.contains("Fake Amp crashed Byboby-lab while starting")), told.toString());
            assertTrue(new PluginGuard(marker, settings).isBlocked(pluginFile.toString(), "ABC"), "the block is remembered");

            restarted.retryPlugin(id);
            waitFor(() -> host.calls.contains("load " + id + " "), "the plugin is loaded again");
            assertTrue(restarted.awaitEngineIdle(5000));
            assertEquals("", restarted.pluginProblem(id));
            assertFalse(new PluginGuard(marker, settings).isBlocked(pluginFile.toString(), "ABC"));
            assertFalse(Files.exists(marker), "no marker is left after calls that returned");
        } finally {
            restarted.close();
        }
    }

    @Test
    void theGuardLeavesNoMarkerAfterACallThatReturnsOrThrows() throws Exception {
        Path marker = dir.resolve("guard.json");
        PluginGuard guard = new PluginGuard(marker, settings);
        assertEquals("ok", guard.watch(ref(), "starting", () -> {
            assertTrue(Files.exists(marker), "the marker is in place during the call");
            return "ok";
        }));
        assertFalse(Files.exists(marker));
        try {
            guard.watch(ref(), "starting", () -> {
                throw new IllegalStateException("plugin threw");
            });
        } catch (IllegalStateException expected) {
            // a Java exception is not a crash
        }
        assertFalse(Files.exists(marker));
        assertTrue(guard.crashedAtLastRun().isEmpty());
        assertTrue(guard.blocked().isEmpty());
    }

    @Test
    void theRigModelKeepsPluginsAndDropsPluginPedalsWithoutOne() {
        RigModel model = RigModel.defaultRig(d);
        RigModel.Pedal p = RigModel.newPluginPedal(ref());
        p.plugin.state = "QUJD";
        model.pedals.add(p);
        RigModel.Pedal broken = RigModel.newPluginPedal(ref());
        broken.plugin = null;
        model.pedals.add(broken);
        RigModel.Pedal drive = RigModel.newPedal(d, "overdrive");
        model.pedals.add(drive);

        List<String> repairs = model.normalise(d);
        assertEquals(2, model.pedals.size());
        assertTrue(repairs.stream().anyMatch(r -> r.contains("plugin")), repairs.toString());
        RigModel back = RigModel.fromJson(model.toJson());
        back.normalise(d);
        assertEquals("QUJD", back.pedals.get(0).plugin.state);
        assertTrue(back.pedals.get(0).plugin.samePlugin(p.plugin));
        assertNull(back.pedals.get(1).plugin);
        assertFalse(model.toJson().contains("\"plugin\":null"), "ordinary pedals store no plugin field");
        assertTrue(d.effects().stream().noneMatch(e -> e.type().equals(EngineDescription.PLUGIN_TYPE)), "the built-in catalogue does not list plugins");
    }

    @Test
    void theLibraryKeepsTheScanAndRecognisesAmpSimulators() {
        PluginLibrary library = new PluginLibrary(engine, settings);
        assertFalse(library.scanned());
        assertEquals(1, library.scan().plugins().size());
        PluginLibrary again = new PluginLibrary(engine, settings);
        assertTrue(again.scanned());
        assertEquals("Fake Amp", again.plugins().get(0).name());
        assertTrue(PluginLibrary.isAmpSimulator(again.plugins().get(0)));
        assertTrue(PluginLibrary.isAmpSimulator(new PluginInfo("x", "TH-U", "Overloud", "", "", "Fx")));
        assertFalse(PluginLibrary.isAmpSimulator(new PluginInfo("x", "Dynamics Pro", "Someone", "", "", "Fx|Dynamics")));
    }
}
