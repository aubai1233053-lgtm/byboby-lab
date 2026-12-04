package com.bybobylab.projects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.core.Json;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The versioned text form of a project ({@code project.json}).
 *
 * <p>Every file carries a {@code formatVersion}. Reading upgrades older versions step by step - one explicit
 * migration per version - before the JSON is bound to the {@link Project} model, tolerates fields it does
 * not know (they are dropped on the next save) and refuses files written by a newer Byboby-lab rather than
 * silently losing what it cannot understand.
 *
 * <p>History:
 * <ul>
 *   <li><b>1</b> - {@code bpm}; linear {@code volume} on tracks and clips; one flat {@code clips} list whose
 *       entries name their {@code track}; {@code loopOn} / {@code loopStart} / {@code loopEnd}; clip {@code take}.</li>
 *   <li><b>2</b> - {@code tempo}; {@code gainDb}; clips nested in their track.</li>
 *   <li><b>3</b> (current) - {@code loop} object; take groups ({@code takeGroup}, {@code takeNumber},
 *       {@code muted}); DI link; track insert rig with {@code rigEnabled}; {@code fileDuration}.</li>
 * </ul>
 */
public final class ProjectFormat {
    private ProjectFormat() {}

    public static final int CURRENT_VERSION = 3;

    /** The upgrade steps, keyed by the version they start from. */
    private static final Map<Integer, Consumer<ObjectNode>> MIGRATIONS = new LinkedHashMap<>();

    static {
        MIGRATIONS.put(1, ProjectFormat::upgrade1to2);
        MIGRATIONS.put(2, ProjectFormat::upgrade2to3);
    }

    /** Serialises a project in the current format (pretty-printed, stable field order). */
    public static String write(Project project) {
        project.formatVersion = CURRENT_VERSION;
        return Json.pretty(project);
    }

    /**
     * Parses a project of any supported version. The result is sanitised ({@link Project#sanitise()}) but has
     * no folder yet.
     *
     * @throws ProjectException when the text is not a project or was written by a newer version
     */
    public static Project parse(String json) {
        JsonNode node = Json.parse(json);
        if (!node.isObject()) throw new ProjectException("The project file is damaged: it does not contain a project description.");
        ObjectNode root = (ObjectNode) node;
        migrate(root);
        Project project;
        try {
            project = Json.convert(root, Project.class);
        } catch (IllegalArgumentException e) {
            throw new ProjectException("The project file is damaged: " + e.getMessage(), e);
        }
        project.sanitise();
        return project;
    }

    /** Upgrades the JSON tree in place to {@link #CURRENT_VERSION}. Returns the version the file had. */
    public static int migrate(ObjectNode root) {
        int original = root.path("formatVersion").asInt(1);
        if (original < 1) original = 1;
        if (original > CURRENT_VERSION) {
            throw new ProjectException("This project was saved by a newer version of Byboby-lab (project format " + original + "; this version reads up to "
                    + CURRENT_VERSION + "). Update Byboby-lab to open it.");
        }
        for (int version = original; version < CURRENT_VERSION; version++) {
            Consumer<ObjectNode> step = MIGRATIONS.get(version);
            if (step == null) throw new ProjectException("No upgrade is known for project format " + version + ".");
            step.accept(root);
            root.put("formatVersion", version + 1);
        }
        root.put("formatVersion", CURRENT_VERSION);
        return original;
    }

    /** Versions this build can read. */
    public static List<Integer> readableVersions() { return List.of(1, 2, 3); }

    // ------------------------------------------------------------------ 1 -> 2
    private static void upgrade1to2(ObjectNode root) {
        if (root.has("bpm")) root.set("tempo", root.remove("bpm"));
        ArrayNode tracks = array(root, "tracks");
        Map<String, ObjectNode> byId = new LinkedHashMap<>();
        for (JsonNode t : tracks) {
            if (!t.isObject()) continue;
            ObjectNode track = (ObjectNode) t;
            volumeToDb(track);
            array(track, "clips");
            byId.put(track.path("id").asText(""), track);
        }
        JsonNode flat = root.remove("clips");
        if (flat != null && flat.isArray()) {
            ObjectNode orphans = null;
            for (JsonNode c : flat) {
                if (!c.isObject()) continue;
                ObjectNode clip = (ObjectNode) c;
                volumeToDb(clip);
                JsonNode owner = clip.remove("track");
                ObjectNode track = byId.get(owner == null ? "" : owner.asText(""));
                if (track == null) {  // a clip that names no existing track is kept on a track of its own
                    if (orphans == null) {
                        orphans = tracks.addObject();
                        orphans.put("id", "recovered");
                        orphans.put("name", "Recovered clips");
                        orphans.putArray("clips");
                    }
                    track = orphans;
                }
                array(track, "clips").add(clip);
            }
        }
    }

    /** The array stored under {@code name}, created (replacing anything that is not an array) when missing. */
    private static ArrayNode array(ObjectNode node, String name) {
        JsonNode existing = node.get(name);
        return existing instanceof ArrayNode a ? a : node.putArray(name);
    }

    private static void volumeToDb(ObjectNode node) {
        JsonNode volume = node.remove("volume");
        if (volume == null || !volume.isNumber()) return;
        double linear = volume.asDouble(1.0);
        node.put("gainDb", linear <= 1.0e-4 ? -80.0 : Math.round(20.0 * Math.log10(linear) * 100.0) / 100.0);
    }

    // ------------------------------------------------------------------ 2 -> 3
    private static void upgrade2to3(ObjectNode root) {
        ObjectNode loop = Json.object();
        JsonNode on = root.remove("loopOn"), start = root.remove("loopStart"), end = root.remove("loopEnd");
        loop.put("enabled", on != null && on.asBoolean(false));
        loop.put("start", start == null ? 0.0 : start.asDouble(0.0));
        loop.put("end", end == null ? 0.0 : end.asDouble(0.0));
        if (!root.has("loop")) root.set("loop", loop);
        for (JsonNode t : array(root, "tracks")) {
            if (!t.isObject()) continue;
            ObjectNode track = (ObjectNode) t;
            if (!track.has("rigEnabled")) track.put("rigEnabled", true);
            for (JsonNode c : array(track, "clips")) {
                if (!c.isObject()) continue;
                ObjectNode clip = (ObjectNode) c;
                JsonNode take = clip.remove("take");
                if (take != null && take.isNumber()) clip.put("takeNumber", take.asInt(0));  // old takes were independent clips: no group
                if (!clip.has("muted")) clip.put("muted", false);
                if (!clip.has("source")) clip.put("source", clip.path("takeNumber").asInt(0) > 0 ? Clip.SOURCE_RECORDING : Clip.SOURCE_IMPORT);
            }
        }
    }
}
