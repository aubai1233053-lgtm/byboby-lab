package com.bybobylab.guitar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.guitar.model.RigModel.Pedal;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import com.bybobylab.settings.SettingsService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The live guitar rig: the model the GUITAR workspace edits and the code that keeps the audio engine in
 * step with it.
 *
 * <p><b>How edits reach the engine.</b>
 * <ul>
 *   <li>Parameter changes, pedal on / off, amplifier on / off / model / parameter are sent with the
 *       engine's immediate, click-free calls ({@code setSlotParam}, {@code setSlotEnabled},
 *       {@code setAmpEnabled}, {@code setAmpModel}, {@code setAmpParam}) on the calling thread.</li>
 *   <li>Structural changes (pedal added, removed, reordered, moved across the amplifier, another rig
 *       loaded) need {@code setRig}, which rebuilds the DSP. It runs on the audio-control thread after a
 *       short delay, so a burst of edits rebuilds the engine once.</li>
 *   <li>Cabinet changes use {@code setCabinet} on the audio-control thread, throttled while a control is
 *       being dragged.</li>
 *   <li>Switching between rigs that have the same pedals in the same places (A/B compare, undo of a knob
 *       move) only sends the values that differ, so tails keep ringing.</li>
 * </ul>
 * The rig is sent again after every {@link AudioDeviceService.EngineStarted}.
 *
 * <p><b>A/B compare.</b> There are two rig slots, A and B, each with its own preset name, modified flag
 * and undo history; one is active (heard and edited), the other is parked.
 *
 * <p><b>Persistence.</b> Both slots are stored in the settings a moment after every change and restored
 * on the next start.
 *
 * <p>Thread-safe. Listeners are called on the thread that made the change (engine notices on the
 * audio-control thread); user-interface listeners hop to the JavaFX thread themselves.
 */
public final class RigService extends AbstractRigTarget implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(RigService.class.getName());

    /** Start of the engine's warning for a plugin pedal that runs without its plugin (Rig.cpp). */
    private static final String PLUGIN_PASS_THROUGH = "A plugin pedal passes the signal through";

    /** Settings key under which the live rig (both slots) is stored. */
    public static final String SETTING_STATE = "guitar.liveRig";
    /** Preset loaded on the very first start. */
    public static final String DEFAULT_PRESET = Preset.BUILT_IN_PREFIX + "clean-studio";
    /** Preset loaded on the first start in demo mode ({@code AppContext.demoMode()}). */
    public static final String DEMO_PRESET = Preset.BUILT_IN_PREFIX + "lead-sustain";

    private static final long STRUCTURE_DELAY_MS = 30, CABINET_DELAY_MS = 40, PERSIST_DELAY_MS = 600;
    /** How often the settings of plugins in the live rig are checked for edits made in their own windows. */
    private static final long PLUGIN_POLL_MS = 700;
    private final long structureDelayMs, cabinetDelayMs, persistDelayMs;

    /** The two rigs that can be compared. */
    public enum Slot {
        A, B;

        public Slot other() { return this == A ? B : A; }
    }

    /** What belongs to a rig besides the model. */
    private record Meta(String presetId, String name, boolean modified) {}

    /** The slot that is not active. */
    private static final class Parked {
        RigModel rig;
        Meta meta;
        History history;

        Parked(RigModel rig, Meta meta, History history) {
            this.rig = rig;
            this.meta = meta;
            this.history = history;
        }
    }

    private final AudioEngine engine;
    private final AppExecutors executors;
    private final SettingsService settings;
    private final PresetService presets;
    private final List<Consumer<String>> noticeListeners = new CopyOnWriteArrayList<>();
    private final Runnable unsubscribeEngine, unsubscribePresets;
    private final PluginInstances plugins;
    private final List<String> undeliveredNotices = new ArrayList<>();
    private ScheduledFuture<?> pluginPoll;
    private boolean pluginPollQueued;

    // --- all guarded by lock ---
    private Slot active = Slot.A;
    private String presetId = "", name = "";
    private boolean modified;
    private Parked parked;
    private boolean rigDirty, cabDirty, syncScheduled, syncing, rigInFlight, closed;
    private final List<Runnable> deferred = new ArrayList<>();
    private ScheduledFuture<?> persistTask;
    private boolean persistPending;

    private volatile String cabinetProblem = "";

    /**
     * Restores the rig stored in the settings; on the first start loads "Clean Studio" (or, with
     * {@code demo}, a rich preset so the board is populated). The rig is sent to the engine right away.
     */
    public RigService(AudioEngine engine, AppExecutors executors, SettingsService settings, EventBus events, PresetService presets, boolean demo) {
        this(engine, executors, settings, events, presets, demo, null);
    }

    /**
     * As above, with the guard that keeps a plugin which crashed the program from being loaded again (it is
     * consulted before the stored rig is sent, so a crashing plugin cannot stop Byboby-lab from starting).
     */
    public RigService(AudioEngine engine, AppExecutors executors, SettingsService settings, EventBus events, PresetService presets, boolean demo,
                      PluginGuard guard) {
        this(engine, executors, settings, events, presets, demo, STRUCTURE_DELAY_MS, CABINET_DELAY_MS, PERSIST_DELAY_MS, guard);
    }

    /** As the public constructor, with explicit delays (milliseconds) for coalescing rebuilds, throttling the cabinet and storing. */
    RigService(AudioEngine engine, AppExecutors executors, SettingsService settings, EventBus events, PresetService presets, boolean demo,
               long structureDelayMs, long cabinetDelayMs, long persistDelayMs) {
        this(engine, executors, settings, events, presets, demo, structureDelayMs, cabinetDelayMs, persistDelayMs, null);
    }

    RigService(AudioEngine engine, AppExecutors executors, SettingsService settings, EventBus events, PresetService presets, boolean demo,
               long structureDelayMs, long cabinetDelayMs, long persistDelayMs, PluginGuard guard) {
        super(engine.description(), null);
        this.engine = engine;
        this.executors = executors;
        this.settings = settings;
        this.presets = presets;
        this.structureDelayMs = structureDelayMs;
        this.cabinetDelayMs = cabinetDelayMs;
        this.persistDelayMs = persistDelayMs;
        this.plugins = new PluginInstances(engine, guard);
        if (guard != null) {
            guard.crashedAtLastRun().ifPresent(b -> notice(PluginGuard.describe(b) + " and is switched off now, so Byboby-lab can start. Its pedal passes "
                    + "the guitar through. Select the pedal to try it again."));
        }
        synchronized (lock) {
            if (!restore(settings.getString(SETTING_STATE, ""))) {
                Preset first = presets.find(demo ? DEMO_PRESET : DEFAULT_PRESET).or(() -> presets.all().stream().findFirst()).orElse(null);
                if (first != null) {
                    rig = prepared(first.rig());
                    presetId = first.id();
                    name = first.name();
                }
                parked = new Parked(rig.copy(), new Meta(presetId, name, false), new History());
            }
            rigDirty = true;
            requestSync(0);
        }
        unsubscribeEngine = events.subscribe(AudioDeviceService.EngineStarted.class, e -> resend());
        unsubscribePresets = presets.addChangeListener(this::presetsChanged);
        if (engine.pluginHostingAvailable()) {
            try {
                pluginPoll = executors.scheduler().scheduleWithFixedDelay(this::queuePluginPoll, PLUGIN_POLL_MS, PLUGIN_POLL_MS, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException shuttingDown) {
                pluginPoll = null;
            }
        }
    }

    // ------------------------------------------------------------------ plugins
    @Override public boolean supportsPlugins() { return engine.pluginHostingAvailable(); }

    /**
     * Opens the window of a plugin pedal's plugin. A pedal that was just added is first loaded by the rig
     * update under way, so this waits for the engine to catch up (on an I/O thread), then opens the window on
     * the audio-control thread. Problems become notices.
     */
    @Override
    public void openPluginWindow(String pedalId) {
        try {
            executors.io().execute(() -> {
                awaitEngineIdle(20_000);
                try {
                    executors.audioControl().execute(() -> {
                        boolean running = plugins.isLoaded(pedalId);
                        String error = plugins.showEditor(pedalId);
                        if (!error.isEmpty()) notice(running ? "The plugin window could not be opened: " + error : error);
                    });
                } catch (RejectedExecutionException shuttingDown) {
                    // closing
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            // closing
        }
    }

    /** Why the plugin of a plugin pedal is not running (blocked after a crash, not installed, refused to start), or "". */
    @Override
    public String pluginProblem(String pedalId) { return plugins.problemOf(pedalId); }

    /**
     * Tries the plugin of a pedal again: lifts a block from an earlier crash and sends the rig, which loads it.
     * If it crashes again, Byboby-lab closes and blocks it at the next start.
     */
    @Override
    public void retryPlugin(String pedalId) {
        RigModel.PluginRef ref;
        synchronized (lock) {
            ref = rig.pedals.stream().filter(p -> p.id.equals(pedalId) && p.hostsPlugin()).findFirst().map(p -> p.plugin).orElse(null);
        }
        if (ref == null) return;
        RigModel.PluginRef plugin = ref.copy();
        try {
            executors.audioControl().execute(() -> {
                plugins.unblock(plugin);
                resend();
            });
        } catch (RejectedExecutionException shuttingDown) {
            // closing
        }
    }

    /** Scheduler thread: hands a check of the plugins' settings to the audio-control thread, once at a time. */
    private void queuePluginPoll() {
        synchronized (lock) {
            if (closed || pluginPollQueued || rig.pedals.stream().noneMatch(Pedal::hostsPlugin)) return;
            pluginPollQueued = true;
        }
        try {
            executors.audioControl().execute(this::pollPlugins);
        } catch (RejectedExecutionException shuttingDown) {
            synchronized (lock) {
                pluginPollQueued = false;
            }
        }
    }

    /** Audio-control thread: takes settings changed inside plugin windows into the live rig. */
    private void pollPlugins() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        synchronized (lock) {
            pluginPollQueued = false;
            for (Pedal p : rig.pedals) if (p.hostsPlugin()) ids.add(p.id);
        }
        Map<String, String> changed = plugins.poll(ids);
        if (changed.isEmpty()) return;
        boolean any = false;
        synchronized (lock) {
            for (Map.Entry<String, String> e : changed.entrySet()) any |= storePluginState(e.getKey(), e.getValue());
            if (any) {
                modified = true;
                schedulePersist();
            }
        }
        if (any) fireChanged();
    }

    private void notice(String message) {
        LOG.warning(message);
        synchronized (undeliveredNotices) {
            if (noticeListeners.isEmpty()) {
                undeliveredNotices.add(message);  // nobody listens yet (start-up): handed to the first listener
                return;
            }
        }
        for (Consumer<String> l : noticeListeners) {
            try {
                l.accept(message);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "A rig notice listener failed", e);
            }
        }
    }

    /** Plugin pedals of a rig, as private copies. */
    private static List<Pedal> pluginPedals(RigModel rig) {
        List<Pedal> list = new ArrayList<>();
        for (Pedal p : rig.pedals) if (p.hostsPlugin()) list.add(p.copy());
        return list;
    }

    /** True when two rigs of the same structure differ in the settings of a plugin. */
    private static boolean pluginSettingsDiffer(RigModel from, RigModel to) {
        for (int i = 0; i < to.pedals.size(); i++) {
            Pedal a = from.pedals.get(i), b = to.pedals.get(i);
            if (b.hostsPlugin() && a.plugin != null && b.plugin != null && !a.plugin.state.equals(b.plugin.state)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ the rig other parts use
    /** A copy of the rig that is live right now. */
    public RigModel current() { return rig(); }

    /** Name of the preset the live rig was loaded from or saved as; "" when it has none. */
    public String currentName() {
        synchronized (lock) {
            return name;
        }
    }

    /** Id of the preset the live rig belongs to; "" when it was not loaded from a preset (or that preset was deleted). */
    public String currentPresetId() {
        synchronized (lock) {
            return presetId;
        }
    }

    /** True when the live rig differs from what was loaded or last saved. */
    public boolean isModified() {
        synchronized (lock) {
            return modified;
        }
    }

    /**
     * Makes a copy of {@code rig} the live rig (in the active slot). The rig is normalised first.
     * The previous rig can be brought back with {@link #undo()}.
     *
     * @param name what to call it ("" for none); it is not linked to a stored preset
     */
    public void load(RigModel rig, String name) { loadInternal(rig, "", name == null ? "" : name.trim()); }

    /** Loads a preset into the active slot. Returns false when no preset has that id. */
    public boolean loadPreset(String presetId) {
        Optional<Preset> preset = presets.find(presetId);
        if (preset.isEmpty()) return false;
        loadInternal(preset.get().rig(), preset.get().id(), preset.get().name());
        return true;
    }

    /** Loads the preset after the current one in the library order (wrapping around). */
    public boolean nextPreset() { return stepPreset(1); }

    /** Loads the preset before the current one in the library order (wrapping around). */
    public boolean previousPreset() { return stepPreset(-1); }

    /**
     * Records that the live rig is now stored as the given preset (after "Save" / "Save as"): takes over
     * its id and name and clears the modified flag.
     */
    public void markSaved(String presetId, String name) {
        synchronized (lock) {
            this.presetId = presetId == null ? "" : presetId;
            this.name = name == null ? "" : name;
            this.modified = false;
            schedulePersist();
        }
        fireChanged();
    }

    // ------------------------------------------------------------------ A/B compare
    public Slot activeSlot() {
        synchronized (lock) {
            return active;
        }
    }

    /** Preset name of a slot ("" when it has none). */
    public String slotName(Slot slot) {
        synchronized (lock) {
            return slot == active ? name : parked.meta.name();
        }
    }

    /** A copy of the rig in a slot. */
    public RigModel slotRig(Slot slot) {
        synchronized (lock) {
            return (slot == active ? rig : parked.rig).copy();
        }
    }

    /** Makes the other slot the one that is heard and edited. */
    public void toggleSlot() {
        Slot next;
        synchronized (lock) {
            next = active.other();
        }
        switchTo(next);
    }

    public void switchTo(Slot slot) {
        synchronized (lock) {
            if (slot == null || slot == active) return;
            RigModel before = rig;
            Parked current = new Parked(rig, new Meta(presetId, name, modified), history);
            rig = parked.rig;
            history = parked.history;
            restoreMeta(parked.meta);
            parked = current;
            active = slot;
            transition(before, rig);
            schedulePersist();
        }
        fireChanged();
    }

    /**
     * Copies one slot onto the other (rig, preset name and modified flag). When the destination is the
     * active slot this changes what is heard and can be undone.
     */
    public void copySlot(Slot from, Slot to) {
        synchronized (lock) {
            if (from == null || to == null || from == to) return;
            if (from == active) {
                parked = new Parked(rig.copy(), new Meta(presetId, name, modified), new History());
            } else {
                remember(null);
                RigModel before = rig;
                rig = parked.rig.copy();
                restoreMeta(parked.meta);
                transition(before, rig);
            }
            schedulePersist();
        }
        fireChanged();
    }

    // ------------------------------------------------------------------ engine feedback
    /**
     * Subscribes to problems the engine reports while applying the rig - in practice an impulse response
     * that cannot be read. The text is complete and meant for the user. Called on a worker thread.
     */
    public Runnable addNoticeListener(Consumer<String> listener) {
        List<String> missed;
        synchronized (undeliveredNotices) {
            noticeListeners.add(listener);
            missed = new ArrayList<>(undeliveredNotices);  // what happened before anyone listened (a plugin blocked at start-up)
            undeliveredNotices.clear();
        }
        for (String message : missed) {
            try {
                listener.accept(message);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "A rig notice listener failed", e);
            }
        }
        return () -> noticeListeners.remove(listener);
    }

    /** Why the engine could not load the current impulse response, or "" when the cabinet is fine. */
    public String cabinetProblem() { return cabinetProblem; }

    /** Sends the whole rig to the engine again (done automatically when the audio device (re)starts). */
    public void resend() {
        synchronized (lock) {
            rigDirty = true;
            requestSync(0);
        }
    }

    /**
     * Waits until everything that was changed has reached the engine.
     *
     * @return false when that did not happen within the timeout
     */
    public boolean awaitEngineIdle(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (lock) {
            while (syncScheduled || syncing) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) return false;
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /** Stores the rig now (normally done automatically shortly after a change). */
    public void persistNow() {
        String json;
        synchronized (lock) {
            persistPending = false;
            json = stateJson();
        }
        settings.put(SETTING_STATE, json);
    }

    /** Stores the rig and stops listening to the engine and the preset library. */
    @Override
    public void close() {
        java.util.Set<String> pluginIds = new java.util.HashSet<>();
        synchronized (lock) {
            if (closed) return;
            closed = true;
            if (persistTask != null) persistTask.cancel(false);
            if (pluginPoll != null) pluginPoll.cancel(false);
            for (Pedal p : rig.pedals) if (p.hostsPlugin()) pluginIds.add(p.id);
        }
        unsubscribeEngine.run();
        unsubscribePresets.run();
        if (!pluginIds.isEmpty()) {
            // the last edits made in a plugin window are kept, then the plugins are closed properly
            try {
                Map<String, String> changed = plugins.poll(pluginIds);
                synchronized (lock) {
                    for (Map.Entry<String, String> e : changed.entrySet()) if (storePluginState(e.getKey(), e.getValue())) modified = true;
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Could not read the plugins' settings before closing", e);
            }
        }
        persistNow();
        try {
            plugins.closeAll();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Could not close the plugins", e);
        }
    }

    // ------------------------------------------------------------------ RigTarget
    @Override public boolean isLive() { return true; }

    @Override
    public int engineSlotOf(String pedalId) {
        synchronized (lock) {
            return rig.engineSlotOf(description, pedalId);
        }
    }

    // ------------------------------------------------------------------ hooks: model edit -> engine
    @Override
    protected void onPedalParam(int engineSlot, int paramIndex, float value) { direct(() -> engine.setSlotParam(engineSlot, paramIndex, value)); }

    @Override
    protected void onPedalEnabled(int engineSlot, boolean enabled) { direct(() -> engine.setSlotEnabled(engineSlot, enabled)); }

    @Override
    protected void onAmpEnabled(boolean enabled) { direct(() -> engine.setAmpEnabled(enabled)); }

    @Override
    protected void onAmpModel(int modelIndex) { direct(() -> engine.setAmpModel(modelIndex)); }

    @Override
    protected void onAmpParam(int paramIndex, float value) { direct(() -> engine.setAmpParam(paramIndex, value)); }

    @Override
    protected void onCabinet() {
        cabDirty = true;
        requestSync(cabinetDelayMs);
    }

    @Override
    protected void onStructure() {
        rigDirty = true;
        requestSync(structureDelayMs);
    }

    @Override
    protected void onReplaced(RigModel before) {
        transition(before, rig);
        schedulePersist();
    }

    @Override
    protected void onEdited() {
        modified = true;
        schedulePersist();
    }

    @Override
    protected Object captureMeta() { return new Meta(presetId, name, modified); }

    @Override
    protected void restoreMeta(Object meta) {
        if (meta instanceof Meta m) {
            presetId = m.presetId();
            name = m.name();
            modified = m.modified();
        }
    }

    // ------------------------------------------------------------------ engine synchronisation (lock held unless noted)
    /**
     * Runs an immediate engine call - unless a {@code setRig} is pending (it will carry the value) or in
     * flight (then the call is replayed on the new rig as soon as it is installed).
     */
    private void direct(Runnable call) {
        if (rigDirty) return;
        if (rigInFlight) deferred.add(call);
        else call.run();
    }

    /** Brings the engine from one rig to another with the cheapest calls that do it. */
    private void transition(RigModel from, RigModel to) {
        if (!sameStructure(from, to) || pluginSettingsDiffer(from, to)) {
            onStructure();  // the full rig is sent; sync() hands the plugins their settings on the way
            return;
        }
        for (int slot = 0; slot < to.pedals.size(); slot++) {
            Pedal a = from.pedals.get(slot), b = to.pedals.get(slot);
            final int s = slot;
            if (a.enabled != b.enabled) onPedalEnabled(s, b.enabled);
            List<com.bybobylab.audio.EngineDescription.ParamDesc> params = description.effect(b.type).orElseThrow().params();
            for (int i = 0; i < params.size(); i++) {
                Float x = a.params.get(params.get(i).id()), y = b.params.get(params.get(i).id());
                if (y != null && !y.equals(x)) onPedalParam(s, i, y);
            }
        }
        if (from.amp.enabled != to.amp.enabled) onAmpEnabled(to.amp.enabled);
        if (!from.amp.model.equals(to.amp.model)) onAmpModel(description.amp().modelIndex(to.amp.model));
        for (int i = 0; i < description.amp().params().size(); i++) {
            String id = description.amp().params().get(i).id();
            Float x = from.amp.params.get(id), y = to.amp.params.get(id);
            if (y != null && !y.equals(x)) onAmpParam(i, y);
        }
        if (!sameCabinet(from.cab, to.cab)) onCabinet();
    }

    private void requestSync(long delayMillis) {
        if (syncScheduled || closed) return;
        syncScheduled = true;
        try {
            if (delayMillis <= 0) executors.audioControl().execute(this::sync);
            else executors.scheduler().schedule(this::submitSync, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            syncScheduled = false;
            lock.notifyAll();
        }
    }

    /** Scheduler thread: hands the work to the audio-control thread. No lock held. */
    private void submitSync() {
        try {
            executors.audioControl().execute(this::sync);
        } catch (RejectedExecutionException shuttingDown) {
            synchronized (lock) {
                syncScheduled = false;
                lock.notifyAll();
            }
        }
    }

    /** Audio-control thread: sends whatever is outstanding - the whole rig, or just the cabinet. No lock held on entry. */
    private void sync() {
        String rigJson = null, cabJson = null, irPath;
        List<Pedal> pluginPedals = List.of();
        java.util.Set<String> pluginIds = new java.util.HashSet<>();
        synchronized (lock) {
            syncScheduled = false;
            irPath = rig.cab.irPath;
            if (rigDirty) {
                rigJson = rig.toEngineJson(description);
                pluginPedals = pluginPedals(rig);
                for (Pedal p : pluginPedals) pluginIds.add(p.id);
                for (Pedal p : parked.rig.pedals) if (p.hostsPlugin()) pluginIds.add(p.id);  // A/B: the other slot's plugins stay loaded
                rigDirty = false;
                cabDirty = false;
                rigInFlight = true;
            } else if (cabDirty) {
                cabJson = rig.cabinetEngineJson(description);
                cabDirty = false;
            }
            syncing = rigJson != null || cabJson != null;
            if (!syncing) {
                lock.notifyAll();
                return;
            }
        }
        try {
            String result = "";
            List<String> pluginProblems = List.of();
            try {
                if (rigJson != null) {
                    // instances first: the rig slots find them by pedal id while the rig is built
                    pluginProblems = plugins.prepare(pluginPedals);
                    plugins.retain(pluginIds);
                }
                result = rigJson != null ? engine.setRig(rigJson) : engine.setCabinet(cabJson);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "The audio engine rejected the rig", e);
                result = String.valueOf(e.getMessage());
            } finally {
                synchronized (lock) {
                    if (rigInFlight) {
                        rigInFlight = false;
                        if (!rigDirty) for (Runnable call : deferred) call.run();  // values changed while the rig was being built
                        deferred.clear();
                    }
                }
            }
            for (String problem : pluginProblems) notice(problem);
            if (result != null && result.startsWith(PLUGIN_PASS_THROUGH)) {
                // the engine's own note about a plugin pedal; the reason is known (and was told once) when there is one
                boolean explained = false;
                for (Pedal p : pluginPedals) explained |= !plugins.problemOf(p.id).isEmpty();
                if (!explained) notice("The audio engine reported a problem with a plugin pedal: " + result);
                result = "";
            }
            report(result == null ? "" : result, irPath, rigJson != null);
            if (!pluginPedals.isEmpty()) fireChanged();  // the pedals show whether their plugin runs
        } finally {
            synchronized (lock) {
                syncing = false;
                lock.notifyAll();
            }
        }
    }

    private void report(String result, String irPath, boolean wholeRig) {
        if (result.isEmpty()) {
            boolean hadProblem = !cabinetProblem.isEmpty();
            cabinetProblem = "";
            if (hadProblem) fireChanged();  // the cabinet panel stops showing the old problem
            return;
        }
        String message;
        if (!irPath.isEmpty()) {
            cabinetProblem = result;
            message = "The impulse response \"" + ImpulseResponseStore.fileName(irPath) + "\" could not be loaded (" + result + "). "
                    + (wholeRig ? "The built-in cabinet is used instead." : "The cabinet sound was not changed.");
        } else {
            cabinetProblem = "";
            message = "The audio engine reported a problem with the " + (wholeRig ? "rig" : "cabinet") + ": " + result;
        }
        LOG.warning(message);
        for (Consumer<String> l : noticeListeners) {
            try {
                l.accept(message);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "A rig notice listener failed", e);
            }
        }
        fireChanged();  // the cabinet panel shows the problem
    }

    // ------------------------------------------------------------------ loading
    private void loadInternal(RigModel next, String newPresetId, String newName) {
        synchronized (lock) {
            remember(null);
            presetId = newPresetId;
            name = newName;
            modified = false;
            replaceLocked(next);
        }
        fireChanged();
    }

    private boolean stepPreset(int direction) {
        List<Preset> all = presets.all();
        if (all.isEmpty()) return false;
        String currentId = currentPresetId();
        int index = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id().equals(currentId)) index = i;
        int next = index < 0 ? (direction > 0 ? 0 : all.size() - 1) : Math.floorMod(index + direction, all.size());
        return loadPreset(all.get(next).id());
    }

    /** The library changed: follow a rename, and let go of a preset that was deleted. */
    private void presetsChanged() {
        boolean changed = false;
        synchronized (lock) {
            Meta now = new Meta(presetId, name, modified);
            Meta updated = follow(now);
            if (!updated.equals(now)) {
                restoreMeta(updated);
                changed = true;
            }
            Meta other = follow(parked.meta);
            if (!other.equals(parked.meta)) {
                parked.meta = other;
                changed = true;
            }
            if (changed) schedulePersist();
        }
        if (changed) fireChanged();
    }

    private Meta follow(Meta meta) {
        if (meta.presetId().isEmpty()) return meta;
        Optional<Preset> preset = presets.find(meta.presetId());
        if (preset.isEmpty()) return new Meta("", meta.name(), true);
        return preset.get().name().equals(meta.name()) ? meta : new Meta(meta.presetId(), preset.get().name(), meta.modified());
    }

    // ------------------------------------------------------------------ persistence (lock held)
    private void schedulePersist() {
        if (closed || persistPending) return;
        persistPending = true;
        try {
            persistTask = executors.scheduler().schedule(this::persistNow, persistDelayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            persistPending = false;
        }
    }

    private String stateJson() {
        ObjectNode root = Json.object();
        root.put("version", 1);
        root.put("active", active.name());
        root.set(active.name(), slotNode(rig, new Meta(presetId, name, modified)));
        root.set(active.other().name(), slotNode(parked.rig, parked.meta));
        return root.toString();
    }

    private static ObjectNode slotNode(RigModel rig, Meta meta) {
        ObjectNode node = Json.object();
        node.put("presetId", meta.presetId());
        node.put("name", meta.name());
        node.put("modified", meta.modified());
        node.set("rig", Json.MAPPER.valueToTree(rig));
        return node;
    }

    /** Reads what {@link #stateJson} wrote. Returns false (changing nothing) when there is nothing usable. */
    private boolean restore(String json) {
        JsonNode root = Json.parse(json);
        if (!root.isObject() || !root.path("A").path("rig").isObject()) return false;
        try {
            Map.Entry<RigModel, Meta> a = readSlot(root.path("A"));
            Map.Entry<RigModel, Meta> b = root.path("B").path("rig").isObject() ? readSlot(root.path("B")) : Map.entry(a.getKey().copy(), a.getValue());
            Slot restored = "B".equals(root.path("active").asText("A")) ? Slot.B : Slot.A;
            Map.Entry<RigModel, Meta> live = restored == Slot.A ? a : b, other = restored == Slot.A ? b : a;
            active = restored;
            rig = live.getKey();
            restoreMeta(live.getValue());
            parked = new Parked(other.getKey(), other.getValue(), new History());
            return true;
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "The stored guitar rig is unreadable; starting with the default preset", e);
            return false;
        }
    }

    private Map.Entry<RigModel, Meta> readSlot(JsonNode node) {
        RigModel model = prepared(RigModel.fromJson(node.path("rig").toString()));
        return Map.entry(model, new Meta(node.path("presetId").asText(""), node.path("name").asText(""), node.path("modified").asBoolean(false)));
    }
}
