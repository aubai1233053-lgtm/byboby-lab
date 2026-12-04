package com.bybobylab.projects;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A recording project: tempo, loop region and the tracks with their clips. This is exactly what
 * {@code project.json} stores (see {@link ProjectFormat}); audio lives as files next to it and is referred
 * to by path only.
 *
 * <p>A project belongs to a folder:
 * <pre>
 *   &lt;Projects folder&gt;\&lt;Project name&gt;\
 *     project.json             this model
 *     project.autosave.json    unsaved state, written while the project is dirty
 *     audio\                   recordings and imported files
 *     exports\                 mixdowns
 *     presets\                 rigs saved with the project
 *     backups\                 previous versions of project.json
 * </pre>
 * Clip paths are relative to the folder, so a project can be moved or renamed freely.
 *
 * <p>The model is plain mutable data and is not thread-safe: the application changes it on one thread only
 * (the JavaFX thread) - normally through {@code com.bybobylab.timeline.Timeline}, which adds invariants and undo.
 */
public final class Project {
    public int formatVersion = ProjectFormat.CURRENT_VERSION;
    public String id = UUID.randomUUID().toString();
    public String name = "Untitled";
    /** Creation time, milliseconds since the epoch. */
    public long created = System.currentTimeMillis();
    /** Time of the last save, milliseconds since the epoch. */
    public long modified = created;
    /** Beats per minute. */
    public double tempo = 120.0;
    public int beatsPerBar = 4;
    public LoopRegion loop = new LoopRegion();
    public List<Track> tracks = new ArrayList<>();

    /** The loop / cycle range of the transport. */
    public static final class LoopRegion {
        public boolean enabled;
        public double start;
        public double end;

        /** True when the region is long enough to loop. */
        public boolean valid() { return end > start + 0.02; }

        /** True when the transport should cycle. */
        public boolean active() { return enabled && valid(); }

        public double length() { return Math.max(0.0, end - start); }

        public LoopRegion copy() {
            LoopRegion l = new LoopRegion();
            l.enabled = enabled;
            l.start = start;
            l.end = end;
            return l;
        }
    }

    private transient Path folder;
    private transient long changeCount, savedCount, autosavedCount;

    // ------------------------------------------------------------------ location
    /** The project folder, or null for a project that has not been stored yet. */
    public Path folder() { return folder; }

    public void setFolder(Path folder) { this.folder = folder == null ? null : folder.toAbsolutePath().normalize(); }

    public Path audioDir() { return folder.resolve(ProjectStore.AUDIO_DIR); }

    public Path exportsDir() { return folder.resolve(ProjectStore.EXPORTS_DIR); }

    public Path presetsDir() { return folder.resolve(ProjectStore.PRESETS_DIR); }

    public Path backupsDir() { return folder.resolve(ProjectStore.BACKUPS_DIR); }

    /** Absolute path of a clip file reference (relative references are resolved against the project folder); null when unusable. */
    public Path resolve(String file) {
        if (file == null || file.isBlank()) return null;
        try {
            Path p = Path.of(file);
            if (p.isAbsolute()) return p.normalize();
            return folder == null ? null : folder.resolve(p).normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** The reference to store for a file: relative with forward slashes when it lies inside the project folder, otherwise absolute. */
    public String relativize(Path file) {
        Path abs = file.toAbsolutePath().normalize();
        if (folder != null && abs.startsWith(folder)) return folder.relativize(abs).toString().replace('\\', '/');
        return abs.toString();
    }

    // ------------------------------------------------------------------ queries
    public Optional<Track> track(String trackId) {
        for (Track t : tracks) if (t.id.equals(trackId)) return Optional.of(t);
        return Optional.empty();
    }

    public int indexOf(String trackId) {
        for (int i = 0; i < tracks.size(); i++) if (tracks.get(i).id.equals(trackId)) return i;
        return -1;
    }

    public Optional<Clip> clip(String clipId) {
        for (Track t : tracks) for (Clip c : t.clips) if (c.id.equals(clipId)) return Optional.of(c);
        return Optional.empty();
    }

    /** The track that holds a clip. */
    public Optional<Track> trackOfClip(String clipId) {
        for (Track t : tracks) for (Clip c : t.clips) if (c.id.equals(clipId)) return Optional.of(t);
        return Optional.empty();
    }

    public Optional<Track> armedTrack() {
        for (Track t : tracks) if (t.armed) return Optional.of(t);
        return Optional.empty();
    }

    /** End of the last audible clip, in seconds. */
    public double length() {
        double end = 0.0;
        for (Track t : tracks) for (Clip c : t.clips) if (!c.muted) end = Math.max(end, c.end());
        return end;
    }

    public int clipCount() {
        int n = 0;
        for (Track t : tracks) n += t.clips.size();
        return n;
    }

    // ------------------------------------------------------------------ change tracking
    /** Records that the model changed since it was last saved. */
    public void markDirty() { changeCount++; }

    /** True when there are changes that have not been written to project.json. */
    public boolean dirty() { return changeCount != savedCount; }

    /** True when there are changes that are in neither project.json nor the autosave file. */
    public boolean needsAutosave() { return dirty() && changeCount != autosavedCount; }

    public long changeCount() { return changeCount; }

    /** Called after the state with the given change count reached project.json. */
    public void markSaved(long atChangeCount) {
        savedCount = atChangeCount;
        autosavedCount = atChangeCount;
    }

    public void markAutosaved(long atChangeCount) { autosavedCount = atChangeCount; }

    // ------------------------------------------------------------------ repair
    /**
     * Makes a freshly loaded (possibly hand-edited or damaged) project safe to work with: fills in missing
     * lists and ids, clamps every value to its range, drops clips without a file and restores the
     * one-active-take rule. Returns a description of each repair.
     */
    public List<String> sanitise() {
        List<String> repairs = new ArrayList<>();
        if (id == null || id.isBlank()) id = UUID.randomUUID().toString();
        if (name == null || name.isBlank()) name = "Untitled";
        if (!(tempo >= 30.0 && tempo <= 300.0)) {
            repairs.add("Tempo " + tempo + " replaced by 120");
            tempo = 120.0;
        }
        if (beatsPerBar < 1 || beatsPerBar > 12) beatsPerBar = 4;
        if (loop == null) loop = new LoopRegion();
        if (!Double.isFinite(loop.start) || loop.start < 0) loop.start = 0;
        if (!Double.isFinite(loop.end) || loop.end < loop.start) loop.end = loop.start;
        if (!loop.valid()) loop.enabled = false;
        if (tracks == null) tracks = new ArrayList<>();
        tracks.removeIf(t -> t == null);
        boolean armedSeen = false;
        Map<String, Boolean> seenIds = new HashMap<>();
        for (Track t : tracks) {
            if (t.id == null || t.id.isBlank() || seenIds.put(t.id, true) != null) t.id = UUID.randomUUID().toString();
            if (t.name == null) t.name = "Track";
            if (t.color == null || !t.color.matches("#[0-9a-fA-F]{6}")) t.color = Track.PALETTE.get(tracks.indexOf(t) % Track.PALETTE.size());
            t.gainDb = clamp(t.gainDb, -80.0, 12.0, 0.0);
            t.pan = clamp(t.pan, -1.0, 1.0, 0.0);
            if (t.armed && armedSeen) t.armed = false;
            armedSeen |= t.armed;
            if (t.clips == null) t.clips = new ArrayList<>();
            for (Iterator<Clip> it = t.clips.iterator(); it.hasNext();) {
                Clip c = it.next();
                if (c == null || c.file == null || c.file.isBlank()) {
                    repairs.add("Removed a clip without an audio file from " + t.name);
                    it.remove();
                    continue;
                }
                if (c.id == null || c.id.isBlank() || seenIds.put(c.id, true) != null) c.id = UUID.randomUUID().toString();
                if (c.name == null) c.name = "";
                if (c.source == null) c.source = Clip.SOURCE_IMPORT;
                if (c.tone == null) c.tone = "";
                if (c.diFile != null && c.diFile.isBlank()) c.diFile = null;
                if (c.takeGroup != null && c.takeGroup.isBlank()) c.takeGroup = null;
                c.fileDuration = clamp(c.fileDuration, 0.0, Double.MAX_VALUE, 0.0);
                c.start = clamp(c.start, 0.0, Double.MAX_VALUE, 0.0);
                c.offset = clamp(c.offset, 0.0, c.fileDuration > 0 ? c.fileDuration : Double.MAX_VALUE, 0.0);
                if (!(c.length > 0.0) || !Double.isFinite(c.length)) c.length = c.fileDuration > c.offset ? c.fileDuration - c.offset : 0.0;
                if (c.fileDuration > 0 && c.offset + c.length > c.fileDuration + 1.0e-9) c.length = c.fileDuration - c.offset;
                if (!(c.length > 0.0)) {
                    repairs.add("Removed the empty clip '" + c.name + "' from " + t.name);
                    it.remove();
                    continue;
                }
                c.gainDb = clamp(c.gainDb, -60.0, 18.0, 0.0);
                c.fadeIn = clamp(c.fadeIn, 0.0, c.length, 0.0);
                c.fadeOut = clamp(c.fadeOut, 0.0, c.length - c.fadeIn, 0.0);
            }
            // exactly one active take per group
            Map<String, List<Clip>> groups = new HashMap<>();
            for (Clip c : t.clips) {
                if (c.inTakeGroup()) groups.computeIfAbsent(c.takeGroup, k -> new ArrayList<>()).add(c);
                else c.muted = false;
            }
            for (List<Clip> group : groups.values()) {
                Clip active = null;
                for (Clip c : group) if (!c.muted && (active == null || c.takeNumber > active.takeNumber)) active = c;
                if (active == null) for (Clip c : group) if (active == null || c.takeNumber > active.takeNumber) active = c;
                for (Clip c : group) c.muted = c != active;
            }
        }
        formatVersion = ProjectFormat.CURRENT_VERSION;
        return repairs;
    }

    private static double clamp(double v, double min, double max, double fallback) {
        return Double.isFinite(v) ? Math.max(min, Math.min(max, v)) : fallback;
    }
}
