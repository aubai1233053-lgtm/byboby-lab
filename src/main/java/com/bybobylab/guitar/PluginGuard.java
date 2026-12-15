package com.bybobylab.guitar;

import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel.PluginRef;
import com.bybobylab.settings.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps a plugin that crashes Byboby-lab from taking it down again at the next start.
 *
 * <p>A plugin runs inside Byboby-lab's process, so when it crashes, the whole program goes with it - and a rig
 * that loads the plugin at start-up would crash every start. Around every call that could do that (loading a
 * plugin, giving it settings, reading them, opening its window) a small marker file names the plugin; it is
 * removed when the call returns. A marker still there at the next start means that plugin crashed the
 * program: it goes on the blocked list and is not loaded again until the user asks for it.
 *
 * <p>Thread-safe.
 */
public final class PluginGuard {
    private static final Logger LOG = Logger.getLogger(PluginGuard.class.getName());
    /** Settings key of the blocked plugins (a JSON array of {@link Blocked}). */
    public static final String SETTING_BLOCKED = "guitar.plugins.blocked";

    /** A plugin that crashed Byboby-lab: which one, when, and during what ("starting", "opening its window", ...). */
    public record Blocked(String path, String classId, String name, String when, String during) {
        public boolean matches(String otherPath, String otherClassId) {
            return path.equalsIgnoreCase(otherPath == null ? "" : otherPath) && (classId.isEmpty() || classId.equals(otherClassId == null ? "" : otherClassId));
        }
    }

    private final Path marker;
    private final SettingsService settings;
    private final List<Blocked> blocked = new CopyOnWriteArrayList<>();
    private final Blocked crashedAtLastRun;

    /**
     * Reads the blocked list and looks for a marker left by a crash.
     *
     * @param marker   the marker file (in Byboby-lab's data folder); null switches the guard off (tests)
     * @param settings where the blocked list is kept
     */
    public PluginGuard(Path marker, SettingsService settings) {
        this.marker = marker;
        this.settings = settings;
        JsonNode stored = Json.parse(settings == null ? "" : settings.getString(SETTING_BLOCKED, ""));
        if (stored.isArray()) for (JsonNode b : stored) blocked.add(read(b));
        Blocked crash = null;
        if (marker != null && Files.isRegularFile(marker)) {
            try {
                crash = read(Json.parse(Files.readString(marker)));
                Files.deleteIfExists(marker);
            } catch (IOException | RuntimeException e) {
                LOG.log(Level.WARNING, "The plugin crash marker could not be read", e);
            }
            if (crash != null && !crash.path().isEmpty()) {
                block(crash);
                LOG.warning("The plugin " + crash.name() + " (" + crash.path() + ") crashed Byboby-lab while " + crash.during() + "; it is blocked now");
            } else {
                crash = null;
            }
        }
        this.crashedAtLastRun = crash;
    }

    /** The plugin that crashed the previous run, if one did. */
    public Optional<Blocked> crashedAtLastRun() { return Optional.ofNullable(crashedAtLastRun); }

    /**
     * Runs a call into a plugin that could crash the program, with the marker naming the plugin in place.
     *
     * @param during what the call does, in words that fit "crashed Byboby-lab while ..." ("starting")
     */
    public <T> T watch(PluginRef plugin, String during, Supplier<T> call) {
        if (marker == null || plugin == null) return call.get();
        synchronized (this) {
            ObjectNode node = Json.object();
            node.put("path", plugin.path);
            node.put("classId", plugin.classId);
            node.put("name", plugin.name);
            node.put("when", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            node.put("during", during);
            try {
                Files.createDirectories(marker.getParent());
                Files.writeString(marker, node.toString());
            } catch (IOException e) {
                LOG.log(Level.WARNING, "The plugin crash marker could not be written", e);
            }
            try {
                return call.get();
            } finally {
                try {
                    Files.deleteIfExists(marker);
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "The plugin crash marker could not be removed", e);
                }
            }
        }
    }

    /** The blocked entry for a plugin, if it is blocked. */
    public Optional<Blocked> blockedEntry(String path, String classId) {
        return blocked.stream().filter(b -> b.matches(path, classId)).findFirst();
    }

    public boolean isBlocked(String path, String classId) { return blockedEntry(path, classId).isPresent(); }

    /** Every blocked plugin. */
    public List<Blocked> blocked() { return List.copyOf(blocked); }

    /** Lets a blocked plugin be loaded again. */
    public synchronized void unblock(String path, String classId) {
        if (blocked.removeIf(b -> b.matches(path, classId))) save();
    }

    private synchronized void block(Blocked b) {
        blocked.removeIf(x -> x.matches(b.path(), b.classId()));
        blocked.add(b);
        save();
    }

    private void save() {
        if (settings == null) return;
        ArrayNode list = Json.MAPPER.createArrayNode();
        for (Blocked b : blocked) list.add(Json.MAPPER.valueToTree(b));
        settings.put(SETTING_BLOCKED, list.toString());
    }

    private static Blocked read(JsonNode n) {
        return new Blocked(n.path("path").asText(""), n.path("classId").asText(""), n.path("name").asText("A plugin"), n.path("when").asText(""),
                n.path("during").asText("starting"));
    }

    /** "AmpliTube 5 crashed Byboby-lab while starting (2026-12-05 15:45)". */
    public static String describe(Blocked b) {
        return (b.name().isBlank() ? "A plugin" : b.name()) + " crashed Byboby-lab while " + b.during() + (b.when().isEmpty() ? "" : " (" + b.when() + ")");
    }

    /** Copies the blocked list for building, e.g., a summary. */
    List<Blocked> snapshot() { return new ArrayList<>(blocked); }
}
