package com.bybobylab.timeline;

import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The editing model of a project: every change to tracks, clips, takes, the loop region and the tempo goes
 * through this class, which keeps the invariants, records undo history and tells its listeners what changed.
 *
 * <p><b>Invariants</b> (hold after every operation): clip start, offset and fades are never negative; a clip
 * is at least {@link #MIN_CLIP_LENGTH} long; {@code offset + length} never exceeds the duration of the file
 * (when that is known); fades fit inside the clip; ids never change; at most one track is armed; in a take
 * group exactly one take is active.
 *
 * <p><b>Undo.</b> Every edit is undoable. History is snapshot-based and bounded ({@link #HISTORY_LIMIT}
 * steps). Continuous gestures - dragging a clip, a fader, the loop region - call the same operation many
 * times; consecutive calls of the same operation on the same object collapse into one undo step until
 * {@link #endGesture()} or another edit intervenes. {@link #compound} groups several edits into one step.
 *
 * <p><b>Takes.</b> Moving, splitting and re-tracking a clip that belongs to a take group applies to every
 * take of the group so that alternatives stay aligned; trimming, gain, fades and deletion apply to the one
 * clip.
 *
 * <p>Pure Java, no audio and no user interface; not thread-safe (use from one thread).
 */
public final class Timeline {
    public static final double MIN_CLIP_LENGTH = 0.01;
    public static final int HISTORY_LIMIT = 100;
    public static final double MIN_TRACK_GAIN_DB = -80.0, MAX_TRACK_GAIN_DB = 12.0;
    public static final double MIN_CLIP_GAIN_DB = -60.0, MAX_CLIP_GAIN_DB = 18.0;
    public static final double MIN_TEMPO = 30.0, MAX_TEMPO = 300.0;

    /** What kind of change happened - tells listeners how much they have to refresh. */
    public enum Change {
        /** Tracks, clips or insert rigs changed: the engine session must be rebuilt. */
        STRUCTURE,
        /** Gain, pan, mute or solo of one track. */
        MIX,
        /** Names, colours, arming: nothing the engine session contains. */
        META,
        LOOP,
        /** Tempo or time signature. */
        TEMPO,
        /** Only the selection or the snap mode (not an edit of the project). */
        SELECTION,
        /** Undo, redo or an outside modification: anything may have changed. */
        RESTORED
    }

    /** A notification; {@code trackId} names the affected track for {@link Change#MIX}, otherwise it may be null. */
    public record Event(Change change, String trackId) {}

    private record State(List<Track> tracks, Project.LoopRegion loop, double tempo, int beatsPerBar) {}

    private final Project project;
    private final int maxTracks;
    private final UndoHistory<State> history = new UndoHistory<>(HISTORY_LIMIT);
    private final List<Consumer<Event>> listeners = new CopyOnWriteArrayList<>();
    private final Selection selection = new Selection();
    private SnapMode snapMode = SnapMode.BEAT;
    private String lastKey;
    private int compoundDepth;
    private boolean compoundPushed;
    private String compoundLabel = "";

    public Timeline(Project project) { this(project, 64); }

    /** @param maxTracks the most tracks the audio engine can play (64) */
    public Timeline(Project project, int maxTracks) {
        this.project = project;
        this.maxTracks = Math.max(1, maxTracks);
    }

    public Project project() { return project; }

    public Selection selection() { return selection; }

    public int maxTracks() { return maxTracks; }

    /** Subscribes to changes; run the returned handle to unsubscribe. */
    public Runnable addListener(Consumer<Event> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void fire(Change change, String trackId) {
        Event e = new Event(change, trackId);
        for (Consumer<Event> l : listeners) l.accept(e);
    }

    // ------------------------------------------------------------------ undo machinery
    private State capture() {
        List<Track> copy = new ArrayList<>(project.tracks.size());
        for (Track t : project.tracks) copy.add(t.copy());
        return new State(copy, project.loop.copy(), project.tempo, project.beatsPerBar);
    }

    /**
     * Brings the project back to a captured state. Tracks and clips that exist in both keep their identity
     * (the objects are updated in place), so references held by views stay valid across undo and redo.
     */
    private void restore(State s) {
        java.util.Map<String, Track> tracksById = new java.util.HashMap<>();
        java.util.Map<String, Clip> clipsById = new java.util.HashMap<>();
        for (Track t : project.tracks) {
            tracksById.put(t.id, t);
            for (Clip c : t.clips) clipsById.put(c.id, c);
        }
        project.tracks.clear();
        for (Track saved : s.tracks()) {
            Track t = tracksById.getOrDefault(saved.id, new Track());
            t.assignSettings(saved);
            t.clips.clear();
            for (Clip savedClip : saved.clips) {
                Clip c = clipsById.getOrDefault(savedClip.id, new Clip());
                c.assign(savedClip);
                t.clips.add(c);
            }
            project.tracks.add(t);
        }
        project.loop = s.loop().copy();
        project.tempo = s.tempo();
        project.beatsPerBar = s.beatsPerBar();
        pruneSelection();
        lastKey = null;
        project.markDirty();
        fire(Change.RESTORED, null);
    }

    /**
     * Runs one edit: remembers the state before it (unless it continues the gesture identified by {@code key}),
     * applies it, and notifies when it changed something.
     */
    private boolean edit(String label, String key, Change change, String trackId, BooleanSupplier mutation) {
        boolean push = compoundDepth > 0 ? !compoundPushed : (key == null || !key.equals(lastKey) || !history.canUndo());
        State before = push ? capture() : null;
        if (!mutation.getAsBoolean()) return false;
        if (push) {
            history.push(compoundDepth > 0 ? compoundLabel : label, before);
            if (compoundDepth > 0) compoundPushed = true;
        }
        lastKey = compoundDepth > 0 ? null : key;
        project.markDirty();
        fire(change, trackId);
        return true;
    }

    /** Groups every edit made by {@code edits} into a single undo step named {@code label}. */
    public void compound(String label, Runnable edits) {
        if (compoundDepth++ == 0) {
            compoundLabel = label;
            compoundPushed = false;
        }
        try {
            edits.run();
        } finally {
            if (--compoundDepth == 0) lastKey = null;
        }
    }

    /** Ends a continuous gesture (mouse released): the next edit starts a new undo step. */
    public void endGesture() { lastKey = null; }

    public boolean canUndo() { return history.canUndo(); }

    public boolean canRedo() { return history.canRedo(); }

    public String undoLabel() { return history.undoLabel(); }

    public String redoLabel() { return history.redoLabel(); }

    public int undoDepth() { return history.undoDepth(); }

    public boolean undo() {
        State s = history.undo(capture());
        if (s == null) return false;
        restore(s);
        return true;
    }

    public boolean redo() {
        State s = history.redo(capture());
        if (s == null) return false;
        restore(s);
        return true;
    }

    /**
     * Tells the timeline that the project was modified behind its back (by another service). The undo history
     * no longer matches and is cleared; listeners refresh everything.
     */
    public void notifyExternalChange() {
        history.clear();
        lastKey = null;
        pruneSelection();
        fire(Change.RESTORED, null);
    }

    // ------------------------------------------------------------------ grid
    public TimeGrid grid() { return new TimeGrid(project.tempo, project.beatsPerBar); }

    public SnapMode snapMode() { return snapMode; }

    public void setSnapMode(SnapMode mode) {
        snapMode = mode == null ? SnapMode.OFF : mode;
        fire(Change.SELECTION, null);
    }

    /** Snaps a time to the current grid (returns it unchanged, but not below zero, when snapping is off). */
    public double snap(double seconds) { return grid().snap(seconds, snapMode); }

    /** End of the last audible clip. */
    public double length() { return project.length(); }

    // ------------------------------------------------------------------ tracks
    /**
     * Appends a track.
     *
     * @throws IllegalStateException when the engine's track limit is reached
     */
    public Track addTrack(String name) { return insertTrack(name, project.tracks.size()); }

    private Track insertTrack(String name, int index) {
        if (project.tracks.size() >= maxTracks) throw new IllegalStateException("A project can have at most " + maxTracks + " tracks.");
        Track t = new Track();
        t.name = name == null || name.isBlank() ? "Track " + (project.tracks.size() + 1) : name.trim();
        t.color = nextColor();
        edit("Add track", null, Change.STRUCTURE, t.id, () -> {
            project.tracks.add(Math.max(0, Math.min(index, project.tracks.size())), t);
            return true;
        });
        return t;
    }

    private String nextColor() {
        Set<String> used = new HashSet<>();
        for (Track t : project.tracks) used.add(t.color);
        for (String c : Track.PALETTE) if (!used.contains(c)) return c;
        return Track.PALETTE.get(project.tracks.size() % Track.PALETTE.size());
    }

    public boolean renameTrack(String trackId, String name) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || name == null || name.isBlank() || name.trim().equals(t.name)) return false;
        return edit("Rename track", null, Change.META, trackId, () -> {
            t.name = name.trim();
            return true;
        });
    }

    public boolean setTrackColor(String trackId, String color) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || color == null || !color.matches("#[0-9a-fA-F]{6}") || color.equalsIgnoreCase(t.color)) return false;
        return edit("Track colour", null, Change.META, trackId, () -> {
            t.color = color.toLowerCase();
            return true;
        });
    }

    /** Removes a track and its clips. */
    public boolean deleteTrack(String trackId) {
        Track t = project.track(trackId).orElse(null);
        if (t == null) return false;
        return edit("Delete track", null, Change.STRUCTURE, trackId, () -> {
            project.tracks.remove(t);
            pruneSelection();
            return true;
        });
    }

    /** Moves a track to a new position (0 = top). */
    public boolean moveTrack(String trackId, int newIndex) {
        int from = project.indexOf(trackId);
        int to = Math.max(0, Math.min(project.tracks.size() - 1, newIndex));
        if (from < 0 || from == to) return false;
        return edit("Move track", null, Change.STRUCTURE, trackId, () -> {
            project.tracks.add(to, project.tracks.remove(from));
            return true;
        });
    }

    public boolean setTrackGainDb(String trackId, double db) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || !Double.isFinite(db)) return false;
        double v = Math.max(MIN_TRACK_GAIN_DB, Math.min(MAX_TRACK_GAIN_DB, db));
        if (v == t.gainDb) return false;
        return edit("Track volume", "gain:" + trackId, Change.MIX, trackId, () -> {
            t.gainDb = v;
            return true;
        });
    }

    public boolean setTrackPan(String trackId, double pan) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || !Double.isFinite(pan)) return false;
        double v = Math.max(-1.0, Math.min(1.0, pan));
        if (v == t.pan) return false;
        return edit("Track pan", "pan:" + trackId, Change.MIX, trackId, () -> {
            t.pan = v;
            return true;
        });
    }

    public boolean setTrackMute(String trackId, boolean mute) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || t.mute == mute) return false;
        return edit(mute ? "Mute track" : "Unmute track", null, Change.MIX, trackId, () -> {
            t.mute = mute;
            return true;
        });
    }

    public boolean setTrackSolo(String trackId, boolean solo) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || t.solo == solo) return false;
        return edit(solo ? "Solo track" : "Unsolo track", null, Change.MIX, trackId, () -> {
            t.solo = solo;
            return true;
        });
    }

    /** Arms a track for recording. Only one input is recorded at a time, so arming a track disarms the others. */
    public boolean setArmed(String trackId, boolean armed) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || t.armed == armed) return false;
        return edit(armed ? "Arm track" : "Disarm track", null, Change.META, trackId, () -> {
            if (armed) for (Track other : project.tracks) other.armed = false;
            t.armed = armed;
            return true;
        });
    }

    public boolean setStereoInput(String trackId, boolean stereo) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || t.stereoInput == stereo) return false;
        return edit("Track input", null, Change.META, trackId, () -> {
            t.stereoInput = stereo;
            return true;
        });
    }

    /** Sets (a copy of) the insert rig of a track; null removes it. */
    public boolean setTrackRig(String trackId, RigModel rig) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || (rig == null && t.rig == null)) return false;
        return edit(rig == null ? "Remove track effects" : "Track effects", null, Change.STRUCTURE, trackId, () -> {
            t.rig = rig == null ? null : rig.copy();
            if (rig != null) t.rigEnabled = true;
            return true;
        });
    }

    public boolean setTrackRigEnabled(String trackId, boolean enabled) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || t.rigEnabled == enabled) return false;
        return edit(enabled ? "Enable track effects" : "Bypass track effects", null, Change.STRUCTURE, trackId, () -> {
            t.rigEnabled = enabled;
            return true;
        });
    }

    // ------------------------------------------------------------------ clips
    /**
     * Adds a clip that plays a whole file.
     *
     * @param file         the reference to store (see {@link Project#relativize})
     * @param fileDuration length of the file in seconds (must be positive)
     * @return the new clip, or null when the track does not exist or the duration is not positive
     */
    public Clip addClip(String trackId, String file, String name, double start, double fileDuration) {
        Clip c = new Clip();
        c.file = file;
        c.name = name == null ? "" : name;
        c.start = start;
        c.length = fileDuration;
        c.fileDuration = fileDuration;
        return addClip(trackId, c);
    }

    /** Adds a prepared clip (its values are brought into range first). Returns it, or null when it cannot be added. */
    public Clip addClip(String trackId, Clip clip) {
        Track t = project.track(trackId).orElse(null);
        if (t == null || clip == null || clip.file == null || clip.file.isBlank() || !normalise(clip)) return null;
        if (project.clip(clip.id).isPresent()) clip.id = UUID.randomUUID().toString();
        edit("Add clip", null, Change.STRUCTURE, trackId, () -> {
            t.clips.add(clip);
            return true;
        });
        return clip;
    }

    /** Brings a clip's values into their ranges; false when no valid clip can be made of it. */
    private static boolean normalise(Clip c) {
        if (!Double.isFinite(c.start) || !Double.isFinite(c.offset) || !Double.isFinite(c.length) || !Double.isFinite(c.fileDuration)) return false;
        c.fileDuration = Math.max(0.0, c.fileDuration);
        c.start = Math.max(0.0, c.start);
        c.offset = Math.max(0.0, c.offset);
        if (c.fileDuration > 0.0) {
            if (c.offset > c.fileDuration - MIN_CLIP_LENGTH) return false;
            if (c.length <= 0.0) c.length = c.fileDuration - c.offset;
            c.length = Math.min(c.length, c.fileDuration - c.offset);
        }
        if (c.length < MIN_CLIP_LENGTH) return false;
        c.gainDb = Double.isFinite(c.gainDb) ? Math.max(MIN_CLIP_GAIN_DB, Math.min(MAX_CLIP_GAIN_DB, c.gainDb)) : 0.0;
        clampFades(c);
        return true;
    }

    private static void clampFades(Clip c) {
        c.fadeIn = Double.isFinite(c.fadeIn) ? Math.max(0.0, Math.min(c.fadeIn, c.length)) : 0.0;
        c.fadeOut = Double.isFinite(c.fadeOut) ? Math.max(0.0, Math.min(c.fadeOut, c.length - c.fadeIn)) : 0.0;
    }

    /** Every take that shares the clip's group (the clip alone when it has none), ordered by take number. */
    public List<Clip> takes(String clipId) {
        Track t = project.trackOfClip(clipId).orElse(null);
        if (t == null) return List.of();
        Clip c = t.clip(clipId).orElseThrow();
        return c.inTakeGroup() ? t.takeGroup(c.takeGroup) : List.of(c);
    }

    /** Moves one clip (with the other takes of its group) to a new start and optionally to another track. */
    public boolean moveClip(String clipId, double newStart, String targetTrackId) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || !Double.isFinite(newStart)) return false;
        return moveClips(List.of(clipId), newStart - c.start, targetTrackId);
    }

    /**
     * Moves clips by {@code delta} seconds, keeping their distances (the move is limited so that none starts
     * before zero). When {@code targetTrackId} names another track and all the clips are on one track, they
     * change track as well. Takes of the same group always move together.
     */
    public boolean moveClips(Collection<String> clipIds, double delta, String targetTrackId) {
        if (!Double.isFinite(delta)) return false;
        LinkedHashSet<Clip> moving = new LinkedHashSet<>();
        Set<Track> sources = new LinkedHashSet<>();
        for (String id : clipIds) {
            Track t = project.trackOfClip(id).orElse(null);
            if (t == null) continue;
            sources.add(t);
            Clip c = t.clip(id).orElseThrow();
            if (c.inTakeGroup()) moving.addAll(t.takeGroup(c.takeGroup));
            else moving.add(c);
        }
        if (moving.isEmpty()) return false;
        double minStart = Double.MAX_VALUE;
        for (Clip c : moving) minStart = Math.min(minStart, c.start);
        double d = Math.max(delta, -minStart);
        Track target = targetTrackId == null ? null : project.track(targetTrackId).orElse(null);
        Track source = sources.size() == 1 ? sources.iterator().next() : null;
        boolean retrack = target != null && source != null && target != source;
        if (Math.abs(d) < 1.0e-9 && !retrack) return false;
        return edit("Move clip", "move:" + new TreeSet<>(clipIds), Change.STRUCTURE, null, () -> {
            for (Clip c : moving) c.start = Math.max(0.0, c.start + d);
            if (retrack) {
                source.clips.removeAll(moving);
                target.clips.addAll(moving);
            }
            return true;
        });
    }

    /**
     * Moves the left edge of a clip to {@code newStart}: the clip starts later (or earlier) in the file by the
     * same amount, so the audio stays where it is on the timeline. The edge cannot go before the start of the
     * file, before zero, or closer than {@link #MIN_CLIP_LENGTH} to the right edge.
     */
    public boolean trimStart(String clipId, double newStart) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || !Double.isFinite(newStart)) return false;
        double delta = newStart - c.start;
        delta = Math.max(delta, -c.offset);
        delta = Math.max(delta, -c.start);
        delta = Math.min(delta, c.length - MIN_CLIP_LENGTH);
        if (Math.abs(delta) < 1.0e-9) return false;
        final double d = delta;
        return edit("Trim clip start", "trimStart:" + clipId, Change.STRUCTURE, null, () -> {
            c.start = Math.max(0.0, c.start + d);
            c.offset = Math.max(0.0, c.offset + d);
            c.length -= d;
            clampFades(c);
            return true;
        });
    }

    /** Moves the right edge of a clip to {@code newEnd}; never beyond the end of the file, never shorter than {@link #MIN_CLIP_LENGTH}. */
    public boolean trimEnd(String clipId, double newEnd) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || !Double.isFinite(newEnd)) return false;
        double length = Math.max(MIN_CLIP_LENGTH, newEnd - c.start);
        if (c.fileDuration > 0.0) length = Math.min(length, c.fileDuration - c.offset);
        if (Math.abs(length - c.length) < 1.0e-9) return false;
        final double l = length;
        return edit("Trim clip end", "trimEnd:" + clipId, Change.STRUCTURE, null, () -> {
            c.length = l;
            clampFades(c);
            return true;
        });
    }

    /**
     * Cuts a clip in two at a timeline position. The left part keeps the id; the returned right part is a new
     * clip on the same file. Fades stay at the outer edges. Other takes of the same group are cut at the same
     * position (where they extend across it) and their right parts form a new take group.
     *
     * @return the right part, or null when {@code time} is not inside the clip
     */
    public Clip split(String clipId, double time) {
        List<Clip> made = splitClips(List.of(clipId), time);
        return made.isEmpty() ? null : made.get(0);
    }

    /** Splits several clips at the same position as one undo step. Returns the right parts of the clips that were actually cut. */
    public List<Clip> splitClips(Collection<String> clipIds, double time) {
        List<Clip> requested = new ArrayList<>();
        for (String id : clipIds) {
            Clip c = project.clip(id).orElse(null);
            if (c != null && canSplit(c, time)) requested.add(c);
        }
        List<Clip> rights = new ArrayList<>();
        if (requested.isEmpty()) return rights;
        edit("Split clip", null, Change.STRUCTURE, null, () -> {
            Set<String> doneGroups = new HashSet<>();
            for (Clip c : requested) {
                Track t = project.trackOfClip(c.id).orElseThrow();
                if (!c.inTakeGroup()) {
                    rights.add(splitOne(t, c, time, null));
                } else if (doneGroups.add(c.takeGroup)) {
                    String newGroup = UUID.randomUUID().toString();
                    for (Clip member : t.takeGroup(c.takeGroup)) {
                        if (!canSplit(member, time)) continue;
                        Clip right = splitOne(t, member, time, newGroup);
                        if (member == c) rights.add(right);
                    }
                    repairGroup(t, c.takeGroup);  // takes that were trimmed differently may leave a side without an active take
                    repairGroup(t, newGroup);
                }
            }
            return true;
        });
        return rights;
    }

    private static boolean canSplit(Clip c, double time) {
        return Double.isFinite(time) && time >= c.start + MIN_CLIP_LENGTH && time <= c.end() - MIN_CLIP_LENGTH;
    }

    private static Clip splitOne(Track t, Clip c, double time, String rightGroup) {
        Clip right = c.duplicate();
        double leftLength = time - c.start;
        right.start = time;
        right.offset = c.offset + leftLength;
        right.length = c.length - leftLength;
        right.fadeIn = 0.0;
        right.takeGroup = rightGroup;
        c.length = leftLength;
        c.fadeOut = 0.0;
        clampFades(c);
        clampFades(right);
        t.clips.add(right);
        return right;
    }

    /** Deletes one clip. If it was the active take of a group, the newest remaining take becomes active. */
    public boolean deleteClip(String clipId) { return deleteClips(List.of(clipId)) > 0; }

    /** Deletes clips as one undo step. Returns how many were removed. */
    public int deleteClips(Collection<String> clipIds) {
        List<Clip> doomed = new ArrayList<>();
        for (String id : clipIds) project.clip(id).ifPresent(doomed::add);
        if (doomed.isEmpty()) return 0;
        edit(doomed.size() == 1 ? "Delete clip" : "Delete clips", null, Change.STRUCTURE, null, () -> {
            for (Clip c : doomed) {
                Track t = project.trackOfClip(c.id).orElse(null);
                if (t == null) continue;
                t.clips.remove(c);
                if (c.inTakeGroup()) repairGroup(t, c.takeGroup);
            }
            pruneSelection();
            return true;
        });
        return doomed.size();
    }

    /** Deletes a clip together with every other take of its group. */
    public int deleteTakeGroup(String clipId) {
        List<String> ids = new ArrayList<>();
        for (Clip c : takes(clipId)) ids.add(c.id);
        if (ids.isEmpty()) return 0;
        Track t = project.trackOfClip(clipId).orElseThrow();
        edit("Delete takes", null, Change.STRUCTURE, t.id, () -> {
            t.clips.removeIf(c -> ids.contains(c.id));
            pruneSelection();
            return true;
        });
        return ids.size();
    }

    /** After a take left its group: make sure one take is active; a group of one becomes an ordinary clip. */
    private static void repairGroup(Track t, String groupId) {
        List<Clip> rest = t.takeGroup(groupId);
        if (rest.isEmpty()) return;
        if (rest.size() == 1) {
            rest.get(0).muted = false;
            rest.get(0).takeGroup = null;
            return;
        }
        boolean anyActive = false;
        for (Clip c : rest) anyActive |= !c.muted;
        if (!anyActive) rest.get(rest.size() - 1).muted = false;
    }

    /** Places a copy of a clip directly after it on the same track. The copy is an ordinary clip (not part of a take group). */
    public Clip duplicateClip(String clipId) {
        Track t = project.trackOfClip(clipId).orElse(null);
        if (t == null) return null;
        Clip c = t.clip(clipId).orElseThrow();
        Clip copy = c.duplicate();
        copy.start = c.end();
        copy.takeGroup = null;
        copy.takeNumber = 0;
        copy.muted = false;
        edit("Duplicate clip", null, Change.STRUCTURE, t.id, () -> {
            t.clips.add(copy);
            return true;
        });
        return copy;
    }

    public boolean renameClip(String clipId, String name) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || name == null || name.trim().equals(c.name)) return false;
        return edit("Rename clip", null, Change.META, null, () -> {
            c.name = name.trim();
            return true;
        });
    }

    public boolean setClipGainDb(String clipId, double db) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || !Double.isFinite(db)) return false;
        double v = Math.max(MIN_CLIP_GAIN_DB, Math.min(MAX_CLIP_GAIN_DB, db));
        if (v == c.gainDb) return false;
        return edit("Clip gain", "clipGain:" + clipId, Change.STRUCTURE, null, () -> {
            c.gainDb = v;
            return true;
        });
    }

    /** Sets both fades in seconds; they are limited so that together they fit inside the clip. */
    public boolean setClipFades(String clipId, double fadeIn, double fadeOut) {
        Clip c = project.clip(clipId).orElse(null);
        if (c == null || !Double.isFinite(fadeIn) || !Double.isFinite(fadeOut)) return false;
        double in = Math.max(0.0, Math.min(fadeIn, c.length));
        double out = Math.max(0.0, Math.min(fadeOut, c.length - in));
        if (in == c.fadeIn && out == c.fadeOut) return false;
        return edit("Clip fades", "fades:" + clipId, Change.STRUCTURE, null, () -> {
            c.fadeIn = in;
            c.fadeOut = out;
            return true;
        });
    }

    // ------------------------------------------------------------------ takes
    /** Makes a take the active one of its group; the others become inactive. */
    public boolean setActiveTake(String clipId) {
        Track t = project.trackOfClip(clipId).orElse(null);
        if (t == null) return false;
        Clip c = t.clip(clipId).orElseThrow();
        if (!c.inTakeGroup() || !c.muted) return false;
        return edit("Choose take", null, Change.STRUCTURE, t.id, () -> {
            for (Clip member : t.takeGroup(c.takeGroup)) {
                if (selection.clipIds.remove(member.id)) selection.clipIds.add(c.id);  // the selection follows the audible take
                member.muted = member != c;
            }
            return true;
        });
    }

    /**
     * Adds a new take next to an existing clip - same position, offset and length, different audio - and makes
     * it the active one (used for re-amping). The clip becomes take 1 of a new group if it had none.
     *
     * @param fileDuration duration of the new file in seconds
     * @return the new take, or null when the source clip does not exist or the file is too short
     */
    public Clip addTake(String sourceClipId, String file, double fileDuration, String name, String source, String tone) {
        Track t = project.trackOfClip(sourceClipId).orElse(null);
        if (t == null || file == null || file.isBlank()) return null;
        Clip src = t.clip(sourceClipId).orElseThrow();
        Clip take = src.duplicate();
        take.file = file;
        take.fileDuration = Math.max(0.0, fileDuration);
        take.name = name == null || name.isBlank() ? src.name : name;
        take.source = source == null ? Clip.SOURCE_REAMP : source;
        take.tone = tone == null ? "" : tone;
        take.muted = false;
        if (!normalise(take)) return null;
        edit("Add take", null, Change.STRUCTURE, t.id, () -> {
            if (!src.inTakeGroup()) {
                src.takeGroup = UUID.randomUUID().toString();
                if (src.takeNumber <= 0) src.takeNumber = 1;
            }
            int highest = 0;
            for (Clip member : t.takeGroup(src.takeGroup)) {
                highest = Math.max(highest, member.takeNumber);
                member.muted = true;
                if (selection.clipIds.remove(member.id)) selection.clipIds.add(take.id);
            }
            take.takeGroup = src.takeGroup;
            take.takeNumber = highest + 1;
            t.clips.add(take);
            return true;
        });
        return take;
    }

    /**
     * Adds the clips of a finished recording to a track as one undo step. The clips are taken as prepared
     * (start, offset, take group, which one is active) after their values have been brought into range.
     *
     * @return the clips that were added
     */
    public List<Clip> addRecordedTakes(String trackId, List<Clip> clips) {
        Track t = project.track(trackId).orElse(null);
        List<Clip> added = new ArrayList<>();
        if (t == null) return added;
        for (Clip c : clips) if (c != null && c.file != null && !c.file.isBlank() && normalise(c)) added.add(c);
        if (added.isEmpty()) return added;
        edit("Record take", null, Change.STRUCTURE, trackId, () -> {
            t.clips.addAll(added);
            return true;
        });
        return added;
    }

    /**
     * Non-destructive re-amping: puts the DI recording of a take on a new track (directly below the take's
     * track) whose insert rig is {@code rig}, at the same position. The original take is left as it is.
     *
     * @return the new track, or null when the clip has no DI recording or the track limit is reached
     */
    public Track placeDiOnNewTrack(String clipId, RigModel rig) {
        Track source = project.trackOfClip(clipId).orElse(null);
        if (source == null || project.tracks.size() >= maxTracks) return null;
        Clip c = source.clip(clipId).orElseThrow();
        if (!c.hasDi()) return null;
        Track[] made = new Track[1];
        compound("DI to new track", () -> {
            Track t = insertTrack(source.name + " DI", project.indexOf(source.id) + 1);
            Clip di = c.duplicate();
            di.file = c.diFile;
            di.diFile = null;
            di.name = (c.name.isBlank() ? source.name : c.name) + " DI";
            di.takeGroup = null;
            di.takeNumber = 0;
            di.muted = false;
            di.source = Clip.SOURCE_DI;
            di.tone = "";
            addClip(t.id, di);
            if (rig != null) setTrackRig(t.id, rig);
            made[0] = t;
        });
        return made[0];
    }

    // ------------------------------------------------------------------ loop and tempo
    /** Sets the loop region (the two times may be given in either order) without changing whether it is on. */
    public boolean setLoop(double a, double b) {
        if (!Double.isFinite(a) || !Double.isFinite(b)) return false;
        double start = Math.max(0.0, Math.min(a, b)), end = Math.max(0.0, Math.max(a, b));
        if (start == project.loop.start && end == project.loop.end) return false;
        return edit("Loop region", "loop", Change.LOOP, null, () -> {
            project.loop.start = start;
            project.loop.end = end;
            if (!project.loop.valid()) project.loop.enabled = false;
            return true;
        });
    }

    /** Switches looping on or off; it cannot be switched on while the region is empty. */
    public boolean setLoopEnabled(boolean enabled) {
        boolean wanted = enabled && project.loop.valid();
        if (wanted == project.loop.enabled) return false;
        return edit(wanted ? "Loop on" : "Loop off", null, Change.LOOP, null, () -> {
            project.loop.enabled = wanted;
            return true;
        });
    }

    public boolean setTempo(double bpm) {
        if (!Double.isFinite(bpm)) return false;
        double v = Math.max(MIN_TEMPO, Math.min(MAX_TEMPO, bpm));
        if (v == project.tempo) return false;
        return edit("Tempo", "tempo", Change.TEMPO, null, () -> {
            project.tempo = v;
            return true;
        });
    }

    public boolean setBeatsPerBar(int beats) {
        int v = Math.max(1, Math.min(12, beats));
        if (v == project.beatsPerBar) return false;
        return edit("Time signature", "beatsPerBar", Change.TEMPO, null, () -> {
            project.beatsPerBar = v;
            return true;
        });
    }

    // ------------------------------------------------------------------ selection
    /** Selects a clip; with {@code additive} it is added to (or, if already selected, removed from) the selection. */
    public void selectClip(String clipId, boolean additive) {
        if (project.clip(clipId).isEmpty()) return;
        if (additive) {
            if (!selection.clipIds.remove(clipId)) selection.clipIds.add(clipId);
        } else {
            if (selection.clipIds.size() == 1 && selection.clipIds.contains(clipId)) return;
            selection.clipIds.clear();
            selection.clipIds.add(clipId);
        }
        project.trackOfClip(clipId).ifPresent(t -> selection.trackId = t.id);
        fire(Change.SELECTION, null);
    }

    public void clearClipSelection() {
        if (selection.clipIds.isEmpty()) return;
        selection.clipIds.clear();
        fire(Change.SELECTION, null);
    }

    /** Selects every audible clip. */
    public void selectAllClips() {
        selection.clipIds.clear();
        for (Track t : project.tracks) for (Clip c : t.clips) if (!c.muted) selection.clipIds.add(c.id);
        fire(Change.SELECTION, null);
    }

    public void selectTrack(String trackId) {
        String id = trackId != null && project.track(trackId).isPresent() ? trackId : null;
        if (java.util.Objects.equals(id, selection.trackId)) return;
        selection.trackId = id;
        fire(Change.SELECTION, null);
    }

    /** Selects a time range (either order). A range shorter than a millisecond clears the selection instead. */
    public void setTimeRange(double a, double b) {
        double start = Math.max(0.0, Math.min(a, b)), end = Math.max(0.0, Math.max(a, b));
        if (!(end - start >= 0.001)) {
            clearTimeRange();
            return;
        }
        if (selection.hasRange && selection.rangeStart == start && selection.rangeEnd == end) return;
        selection.hasRange = true;
        selection.rangeStart = start;
        selection.rangeEnd = end;
        fire(Change.SELECTION, null);
    }

    public void clearTimeRange() {
        if (!selection.hasRange) return;
        selection.hasRange = false;
        selection.rangeStart = selection.rangeEnd = 0.0;
        fire(Change.SELECTION, null);
    }

    /** The selected track, if it still exists. */
    public Optional<Track> selectedTrack() { return selection.trackId == null ? Optional.empty() : project.track(selection.trackId); }

    private void pruneSelection() {
        selection.clipIds.removeIf(id -> project.clip(id).map(c -> c.muted).orElse(true));
        if (selection.trackId != null && project.track(selection.trackId).isEmpty()) selection.trackId = null;
    }
}
