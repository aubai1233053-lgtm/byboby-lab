package com.bybobylab.guitar;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.PluginInstanceStatus;
import com.bybobylab.audio.AudioTypes.PluginLoadResult;
import com.bybobylab.guitar.model.RigModel.Pedal;
import com.bybobylab.guitar.model.RigModel.PluginRef;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps the engine's VST3 plugin instances in step with the plugin pedals of the live rig.
 *
 * <p>The engine keys an instance by the id of its pedal. Before a rig is sent, {@link #prepare} loads what
 * is missing (or was swapped for another plugin) and hands every instance the settings stored in its pedal
 * when they differ from what it has. {@link #retain} closes instances no rig needs any more, and {@link #poll}
 * reads back settings that were changed inside a plugin's own window, so they end up in the rig, its presets
 * and the stored live rig.
 *
 * <p>Every call into a plugin goes through the {@link PluginGuard}: a plugin that crashes the program is
 * blocked at the next start and then skipped here, so the rig (and Byboby-lab) start without it.
 *
 * <p>Every method blocks on the plugin's thread; call them from the audio-control thread. Thread-safe.
 */
final class PluginInstances {
    /** What the engine holds for one pedal id. */
    private static final class Loaded {
        final PluginRef plugin;
        /** The settings the instance has, as far as we know ("" = its defaults). */
        String state;
        /** The plugin's own change counter when its settings were last read or written. */
        long seen;

        Loaded(PluginRef plugin, String state, long seen) {
            this.plugin = plugin.copy();
            this.state = state;
            this.seen = seen;
        }

        boolean holds(PluginRef p) { return plugin.samePlugin(p); }
    }

    private final AudioEngine engine;
    private final PluginGuard guard;
    private final Map<String, Loaded> loaded = new HashMap<>();
    /** Why a pedal's plugin is not running, by pedal id; absent when it runs. */
    private final Map<String, String> problems = new HashMap<>();

    /** @param guard protects against plugins that crash the program; null for none (tests) */
    PluginInstances(AudioEngine engine, PluginGuard guard) {
        this.engine = engine;
        this.guard = guard == null ? new PluginGuard(null, null) : guard;
    }

    /**
     * Makes the engine hold the right instance, with the right settings, for each plugin pedal.
     *
     * @return problems to tell the user about (a plugin missing, blocked or refusing to start); empty when all is well
     */
    synchronized List<String> prepare(List<Pedal> pedals) {
        List<String> reported = new ArrayList<>();
        if (pedals.isEmpty()) return reported;
        if (!engine.pluginHostingAvailable()) {
            reported.add("This version of Byboby-lab cannot run plugins; the plugin pedals pass the guitar through unchanged.");
            return reported;
        }
        for (Pedal p : pedals) {
            PluginRef plugin = p.plugin;
            if (plugin == null) continue;
            String label = plugin.name.isBlank() ? "A plugin" : plugin.name;
            Loaded have = loaded.get(p.id);
            if (have == null || !have.holds(plugin)) {
                Optional<PluginGuard.Blocked> blocked = guard.blockedEntry(plugin.path, plugin.classId);
                String problem = null;
                if (blocked.isPresent()) {
                    problem = PluginGuard.describe(blocked.get()) + ", so it is switched off. Its pedal passes the guitar through unchanged.";
                } else if (!exists(plugin.path)) {
                    problem = label + " is not installed on this PC any more (" + plugin.path + "). Its pedal passes the guitar through unchanged.";
                }
                if (problem != null) {
                    forget(p.id);
                    if (!problem.equals(problems.put(p.id, problem))) reported.add(problem);  // say it once, not on every rig change
                    continue;
                }
                PluginLoadResult r = guard.watch(plugin, "starting", () -> engine.pluginLoad(p.id, plugin.path, plugin.classId, plugin.state));
                if (!r.ok()) {
                    forget(p.id);
                    problem = label + " could not be started: " + r.error() + ". Its pedal passes the guitar through unchanged.";
                    if (!problem.equals(problems.put(p.id, problem))) reported.add(problem);
                    continue;
                }
                problems.remove(p.id);
                if (!r.warning().isEmpty()) reported.add(label + ": " + r.warning());
                loaded.put(p.id, new Loaded(plugin, plugin.state, changesOf(p.id)));
            } else if (!plugin.state.isEmpty() && !plugin.state.equals(have.state)) {
                String error = guard.watch(plugin, "taking its settings", () -> engine.pluginSetState(p.id, plugin.state));
                if (!error.isEmpty()) reported.add(label + " did not take its stored settings: " + error);
                have.state = plugin.state;
                have.seen = changesOf(p.id);
            }
        }
        return reported;
    }

    /** Closes every instance whose pedal id is not in {@code ids}, and forgets the problems of pedals that are gone. */
    synchronized void retain(Set<String> ids) {
        for (String id : new ArrayList<>(loaded.keySet())) if (!ids.contains(id)) forget(id);
        problems.keySet().retainAll(ids);
    }

    /**
     * Settings that changed inside the plugins of the given pedals since they were last read: pedal id to
     * settings. Reads a plugin only when its own change counter moved.
     */
    synchronized Map<String, String> poll(Set<String> ids) {
        Map<String, String> changed = new LinkedHashMap<>();
        if (loaded.isEmpty() || ids.isEmpty()) return changed;
        for (PluginInstanceStatus s : engine.pluginStatus()) {
            Loaded have = loaded.get(s.id());
            if (have == null || !ids.contains(s.id()) || s.changes() == have.seen) continue;
            have.seen = s.changes();
            String state = guard.watch(have.plugin, "saving its settings", () -> engine.pluginGetState(s.id()));
            if (state.isEmpty() || state.equals(have.state)) continue;
            have.state = state;
            changed.put(s.id(), state);
        }
        return changed;
    }

    /** Opens the plugin window of a pedal; returns "" or why it cannot. */
    synchronized String showEditor(String pedalId) {
        Loaded have = loaded.get(pedalId);
        if (have == null) {
            String problem = problems.get(pedalId);
            return problem != null ? problem : "The plugin of this pedal is not running, so its window cannot be opened.";
        }
        return guard.watch(have.plugin, "opening its window", () -> engine.pluginShowEditor(pedalId));
    }

    /** True when the engine holds an instance for this pedal. */
    synchronized boolean isLoaded(String pedalId) { return loaded.containsKey(pedalId); }

    /** Why the plugin of a pedal is not running, or "" when it runs (or the pedal is unknown). */
    synchronized String problemOf(String pedalId) { return problems.getOrDefault(pedalId, ""); }

    /** Lets a plugin that was blocked after a crash be loaded again (at the next rig update). */
    synchronized void unblock(PluginRef plugin) {
        if (plugin == null) return;
        guard.unblock(plugin.path, plugin.classId);
        problems.clear();  // re-evaluated at the next prepare
    }

    /** Closes every instance (and its window). */
    synchronized void closeAll() {
        for (String id : new ArrayList<>(loaded.keySet())) forget(id);
    }

    private void forget(String id) {
        if (loaded.remove(id) != null) engine.pluginUnload(id);
    }

    private long changesOf(String id) {
        for (PluginInstanceStatus s : engine.pluginStatus()) if (s.id().equals(id)) return s.changes();
        return 0;
    }

    private static boolean exists(String path) {
        try {
            return Files.exists(Path.of(path));
        } catch (InvalidPathException e) {
            return false;
        }
    }
}
