package com.bybobylab.guitar;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.guitar.model.RigModel.Pedal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The editing logic shared by every {@link RigTarget}: applying an edit to the model, keeping the model
 * valid, the bounded undo / redo history and change notification. Subclasses decide what else an edit
 * means by overriding the {@code on...} hooks - {@link RigService} forwards them to the audio engine,
 * {@link DetachedRigTarget} does nothing.
 *
 * <p>State is guarded by {@link #lock}; hooks are called with the lock held, listeners without it.
 */
public abstract class AbstractRigTarget implements RigTarget {
    private static final Logger LOG = Logger.getLogger(AbstractRigTarget.class.getName());

    /** Maximum number of undo steps kept. */
    public static final int HISTORY_LIMIT = 100;
    /** Changes of the same control closer together than this form one undo step (a knob sweep). */
    private static final long MERGE_WINDOW_NANOS = 1_200_000_000L;

    /** Undo and redo stacks of one rig. */
    protected static final class History {
        private final Deque<Snapshot> undo = new ArrayDeque<>();
        private final Deque<Snapshot> redo = new ArrayDeque<>();
        private String lastKey;
        private long lastTime;

        void clear() {
            undo.clear();
            redo.clear();
            lastKey = null;
        }
    }

    /** A rig as it was before an edit, plus whatever the subclass wants restored with it. */
    protected record Snapshot(RigModel rig, Object meta) {}

    protected final Object lock = new Object();
    protected final EngineDescription description;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    /** The rig being edited. Guarded by {@link #lock}. */
    protected RigModel rig;
    /** History of {@link #rig}. Guarded by {@link #lock}. */
    protected History history = new History();

    protected AbstractRigTarget(EngineDescription description, RigModel initial) {
        this.description = description;
        this.rig = prepared(initial);
    }

    // ------------------------------------------------------------------ hooks (called with the lock held)
    /** A pedal parameter changed; {@code engineSlot} is the pedal's position in the engine's slot list. */
    protected void onPedalParam(int engineSlot, int paramIndex, float value) {}

    protected void onPedalEnabled(int engineSlot, boolean enabled) {}

    protected void onAmpEnabled(boolean enabled) {}

    protected void onAmpModel(int modelIndex) {}

    protected void onAmpParam(int paramIndex, float value) {}

    protected void onCabinet() {}

    /** Pedals were added, removed, reordered or moved between the sections. */
    protected void onStructure() {}

    /** The whole rig was exchanged (undo, redo, load); {@code before} is the model that was current until now. */
    protected void onReplaced(RigModel before) {}

    /** Called after every edit made through the {@link RigTarget} methods (not for undo / redo). */
    protected void onEdited() {}

    /** Extra state to store with an undo step (the result is handed back to {@link #restoreMeta}). */
    protected Object captureMeta() { return null; }

    protected void restoreMeta(Object meta) {}

    // ------------------------------------------------------------------ RigTarget: queries
    @Override public EngineDescription description() { return description; }

    @Override
    public RigModel rig() {
        synchronized (lock) {
            return rig.copy();
        }
    }

    @Override public boolean isLive() { return false; }

    @Override public int engineSlotOf(String pedalId) { return -1; }

    // ------------------------------------------------------------------ RigTarget: pedals
    @Override
    public String addPedal(String type, boolean post, int sectionIndex) {
        String id;
        synchronized (lock) {
            if (description.effect(type).isEmpty()) throw new IllegalArgumentException("Unknown effect type: " + type);
            if (rig.pedals.size() >= description.maxSlots()) return null;
            remember(null);
            Pedal p = RigModel.newPedal(description, type);
            insert(p, post, sectionIndex);
            id = p.id;
            onStructure();
            onEdited();
        }
        fireChanged();
        return id;
    }

    @Override
    public String addPluginPedal(RigModel.PluginRef plugin, boolean post, int sectionIndex) {
        if (!supportsPlugins() || plugin == null || plugin.path == null || plugin.path.isBlank()) return null;
        String id;
        synchronized (lock) {
            if (rig.pedals.size() >= description.maxSlots()) return null;
            remember(null);
            Pedal p = RigModel.newPluginPedal(plugin);
            insert(p, post, sectionIndex);
            id = p.id;
            onStructure();
            onEdited();
        }
        fireChanged();
        return id;
    }

    @Override
    public String duplicatePedal(String pedalId) {
        String id;
        synchronized (lock) {
            Pedal source = pedal(pedalId);
            if (source == null || rig.pedals.size() >= description.maxSlots()) return null;
            remember(null);
            Pedal copy = source.copy();
            copy.id = UUID.randomUUID().toString();
            rig.pedals.add(rig.pedals.indexOf(source) + 1, copy);
            id = copy.id;
            onStructure();
            onEdited();
        }
        fireChanged();
        return id;
    }

    @Override
    public void removePedal(String pedalId) {
        synchronized (lock) {
            Pedal p = pedal(pedalId);
            if (p == null) return;
            remember(null);
            rig.pedals.remove(p);
            onStructure();
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void movePedal(String pedalId, boolean post, int sectionIndex) {
        synchronized (lock) {
            Pedal p = pedal(pedalId);
            if (p == null) return;
            List<String> before = order();
            boolean wasPost = p.post;
            RigModel snapshot = rig.copy();
            rig.pedals.remove(p);
            insert(p, post, sectionIndex);
            if (wasPost == post && before.equals(order())) return;  // dropped where it already was
            rememberSnapshot(snapshot);
            onStructure();
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void setPedalEnabled(String pedalId, boolean enabled) {
        synchronized (lock) {
            Pedal p = pedal(pedalId);
            if (p == null || p.enabled == enabled) return;
            remember(null);
            p.enabled = enabled;
            onPedalEnabled(rig.pedals.indexOf(p), enabled);
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void setPedalParam(String pedalId, String paramId, float value) {
        synchronized (lock) {
            Pedal p = pedal(pedalId);
            EffectDesc effect = p == null ? null : description.effect(p.type).orElse(null);
            int index = effect == null ? -1 : effect.paramIndex(paramId);
            if (index < 0) return;
            float v = quantise(effect.params().get(index), value);
            Float old = p.params.get(paramId);
            if (old != null && old == v) return;
            remember("pedal:" + pedalId + ":" + paramId);
            p.params.put(paramId, v);
            onPedalParam(rig.pedals.indexOf(p), index, v);
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void resetPedal(String pedalId) {
        synchronized (lock) {
            Pedal p = pedal(pedalId);
            EffectDesc effect = p == null ? null : description.effect(p.type).orElse(null);
            if (effect == null) return;
            boolean changed = false;
            for (ParamDesc param : effect.params()) changed |= !Float.valueOf(param.def()).equals(p.params.get(param.id()));
            if (!changed) return;
            remember(null);
            int slot = rig.pedals.indexOf(p);
            for (int i = 0; i < effect.params().size(); i++) {
                ParamDesc param = effect.params().get(i);
                if (Float.valueOf(param.def()).equals(p.params.get(param.id()))) continue;
                p.params.put(param.id(), param.def());
                onPedalParam(slot, i, param.def());
            }
            onEdited();
        }
        fireChanged();
    }

    // ------------------------------------------------------------------ RigTarget: amplifier
    @Override
    public void setAmpEnabled(boolean enabled) {
        synchronized (lock) {
            if (rig.amp.enabled == enabled) return;
            remember(null);
            rig.amp.enabled = enabled;
            onAmpEnabled(enabled);
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void setAmpModel(String modelId) {
        synchronized (lock) {
            int index = description.amp().modelIndex(modelId);
            if (index < 0 || modelId.equals(rig.amp.model)) return;
            remember(null);
            rig.amp.model = modelId;
            onAmpModel(index);
            onEdited();
        }
        fireChanged();
    }

    @Override
    public void setAmpParam(String paramId, float value) {
        synchronized (lock) {
            int index = description.amp().paramIndex(paramId);
            if (index < 0) return;
            float v = quantise(description.amp().params().get(index), value);
            Float old = rig.amp.params.get(paramId);
            if (old != null && old == v) return;
            remember("amp:" + paramId);
            rig.amp.params.put(paramId, v);
            onAmpParam(index, v);
            onEdited();
        }
        fireChanged();
    }

    // ------------------------------------------------------------------ RigTarget: cabinet
    @Override
    public void editCabinet(String what, Consumer<RigModel.Cabinet> edit) {
        synchronized (lock) {
            RigModel.Cabinet next = rig.cab.copy();
            edit.accept(next);
            sanitise(next, rig.cab);
            if (sameCabinet(next, rig.cab)) return;
            remember(what == null ? null : "cab:" + what);
            rig.cab = next;
            onCabinet();
            onEdited();
        }
        fireChanged();
    }

    // ------------------------------------------------------------------ RigTarget: history
    @Override
    public boolean canUndo() {
        synchronized (lock) {
            return !history.undo.isEmpty();
        }
    }

    @Override
    public boolean canRedo() {
        synchronized (lock) {
            return !history.redo.isEmpty();
        }
    }

    @Override
    public void undo() { step(true); }

    @Override
    public void redo() { step(false); }

    private void step(boolean back) {
        synchronized (lock) {
            Deque<Snapshot> from = back ? history.undo : history.redo, to = back ? history.redo : history.undo;
            if (from.isEmpty()) return;
            Snapshot target = from.pop();
            to.push(new Snapshot(rig, captureMeta()));  // the current model becomes history; it is replaced below
            RigModel before = rig;
            rig = target.rig().copy();
            keepPluginSettings(before, rig);
            restoreMeta(target.meta());
            history.lastKey = null;
            onReplaced(before);
        }
        fireChanged();
    }

    @Override
    public Runnable addChangeListener(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    // ------------------------------------------------------------------ for subclasses
    /** Notifies the listeners. Call without holding the lock. */
    protected final void fireChanged() {
        for (Runnable l : listeners) {
            try {
                l.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "A rig listener failed", e);
            }
        }
    }

    /**
     * Records the current rig as an undo step before it is changed. Call with the lock held.
     *
     * @param key identifies the control being moved so that a sweep becomes one step; null never merges
     */
    protected final void remember(String key) {
        long now = System.nanoTime();
        History h = history;
        if (key != null && key.equals(h.lastKey) && now - h.lastTime < MERGE_WINDOW_NANOS && !h.undo.isEmpty()) {
            h.lastTime = now;
            return;
        }
        push(rig.copy(), key, now);
    }

    private void rememberSnapshot(RigModel before) { push(before, null, System.nanoTime()); }

    private void push(RigModel before, String key, long now) {
        History h = history;
        h.undo.push(new Snapshot(before, captureMeta()));
        while (h.undo.size() > HISTORY_LIMIT) h.undo.removeLast();
        h.redo.clear();
        h.lastKey = key;
        h.lastTime = now;
    }

    /** Exchanges the whole rig for a prepared copy of {@code next} and reports it through {@link #onReplaced}. Lock held. */
    protected final void replaceLocked(RigModel next) {
        RigModel before = rig;
        rig = prepared(next);
        history.lastKey = null;
        onReplaced(before);
    }

    /**
     * A private copy that is valid for the engine: normalised, every pedal with its own id, and the
     * pre-amp pedals ordered before the post-amp pedals (the order within each section is kept, so the
     * sound does not change).
     */
    protected final RigModel prepared(RigModel source) {
        RigModel copy = source == null ? RigModel.defaultRig(description) : source.copy();
        copy.normalise(description);
        Set<String> ids = new HashSet<>();
        List<Pedal> pre = new ArrayList<>(), post = new ArrayList<>();
        for (Pedal p : copy.pedals) {
            if (!ids.add(p.id)) {
                p.id = UUID.randomUUID().toString();
                ids.add(p.id);
            }
            (p.post ? post : pre).add(p);
        }
        pre.addAll(post);
        copy.pedals = pre;
        return copy;
    }

    /**
     * Settings made inside a plugin's own window are not part of Byboby-lab's undo history: undo / redo keep
     * what the plugin has now for every plugin pedal that is in both rigs.
     */
    private static void keepPluginSettings(RigModel from, RigModel to) {
        for (Pedal p : to.pedals) {
            if (!p.hostsPlugin() || p.plugin == null) continue;
            for (Pedal q : from.pedals)
                if (q.id.equals(p.id) && q.hostsPlugin() && p.plugin.samePlugin(q.plugin)) p.plugin.state = q.plugin.state;
        }
    }

    /**
     * Stores settings a plugin reports for one of its pedals: no undo step, no engine call (the plugin already
     * has them). Returns false when nothing changed. Lock held.
     */
    protected final boolean storePluginState(String pedalId, String state) {
        Pedal p = pedal(pedalId);
        if (p == null || !p.hostsPlugin() || p.plugin == null || state == null || state.isEmpty() || state.equals(p.plugin.state)) return false;
        p.plugin.state = state;
        for (Snapshot s : history.undo) keepPluginSettings(rig, s.rig());  // undo must not bring back older plugin settings
        for (Snapshot s : history.redo) keepPluginSettings(rig, s.rig());
        return true;
    }

    /**
     * True when both rigs have the same pedals of the same types in the same sections and order (and, for
     * plugin pedals, the same plugin under the same id - the engine keys plugin instances by pedal id).
     */
    protected static boolean sameStructure(RigModel a, RigModel b) {
        if (a.pedals.size() != b.pedals.size()) return false;
        for (int i = 0; i < a.pedals.size(); i++) {
            Pedal x = a.pedals.get(i), y = b.pedals.get(i);
            if (!x.type.equals(y.type) || x.post != y.post) return false;
            if (x.hostsPlugin() && (!x.id.equals(y.id) || x.plugin == null || !x.plugin.samePlugin(y.plugin))) return false;
        }
        return true;
    }

    protected static boolean sameCabinet(RigModel.Cabinet a, RigModel.Cabinet b) {
        return a.enabled == b.enabled && a.model.equals(b.model) && a.irPath.equals(b.irPath) && a.micType.equals(b.micType)
                && a.micPosition == b.micPosition && a.micDistance == b.micDistance && a.levelDb == b.levelDb;
    }

    // ------------------------------------------------------------------ internals
    private Pedal pedal(String id) {
        if (id == null) return null;
        for (Pedal p : rig.pedals) if (p.id.equals(id)) return p;
        return null;
    }

    private List<String> order() {
        List<String> ids = new ArrayList<>(rig.pedals.size());
        for (Pedal p : rig.pedals) ids.add(p.id);
        return ids;
    }

    /** Puts a pedal (not currently in the list) at a position of a section, keeping pre-amp pedals first. */
    private void insert(Pedal p, boolean post, int sectionIndex) {
        int pre = 0;
        for (Pedal other : rig.pedals) if (!other.post) pre++;
        int size = post ? rig.pedals.size() - pre : pre;
        int index = sectionIndex < 0 || sectionIndex > size ? size : sectionIndex;
        p.post = post;
        rig.pedals.add((post ? pre : 0) + index, p);
    }

    private static float quantise(ParamDesc param, float value) {
        float v = param.clamp(value);
        return param.isToggle() || param.isChoice() ? Math.round(v) : v;
    }

    private void sanitise(RigModel.Cabinet c, RigModel.Cabinet fallback) {
        if (c.model == null || description.cabinet().modelIndex(c.model) < 0) c.model = fallback.model;
        if (c.micType == null || !description.cabinet().microphones().contains(c.micType)) c.micType = fallback.micType;
        if (c.irPath == null) c.irPath = "";
        c.micPosition = Float.isNaN(c.micPosition) ? fallback.micPosition : Math.max(0f, Math.min(1f, c.micPosition));
        c.micDistance = Float.isNaN(c.micDistance) ? fallback.micDistance : Math.max(0f, Math.min(1f, c.micDistance));
        c.levelDb = Float.isNaN(c.levelDb) ? fallback.levelDb : Math.max(-24f, Math.min(12f, c.levelDb));
    }
}
