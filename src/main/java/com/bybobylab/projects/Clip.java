package com.bybobylab.projects;

import java.util.UUID;

/**
 * A region of one audio file placed on a track.
 *
 * <p>All times are seconds. {@link #start} is the position on the timeline, {@link #offset} is where in the
 * file the clip begins and {@link #length} is how long it sounds, so trimming changes offset / length,
 * splitting makes two clips on the same file and moving changes only the start. The audio itself is never
 * copied or modified by an edit.
 *
 * <p>Takes: clips of one track that share a {@link #takeGroup} are alternative takes of the same passage.
 * Exactly one of them is active; the others carry {@link #muted} and are neither drawn nor played.
 */
public final class Clip {
    public static final String SOURCE_RECORDING = "recording";
    public static final String SOURCE_IMPORT = "import";
    public static final String SOURCE_REAMP = "reamp";
    public static final String SOURCE_DI = "di";

    /** Stable identity (survives every edit, undo and save). */
    public String id = UUID.randomUUID().toString();
    public String name = "";
    /** Audio file: relative to the project folder (forward slashes), or absolute for external files that were not copied. */
    public String file = "";
    /** The dry DI recording made together with this take (same timing), or null when no DI was recorded. */
    public String diFile;
    public double start;
    public double offset;
    public double length;
    /** Duration of the audio file in seconds; 0 when unknown (then trimming is not bounded by the file). */
    public double fileDuration;
    public double gainDb;
    public double fadeIn;
    public double fadeOut;
    /** Id shared by alternative takes of the same passage; null for an ordinary clip. */
    public String takeGroup;
    /** Number of the take inside its group (1 = first). 0 for an ordinary clip. */
    public int takeNumber;
    /** True for an inactive take. */
    public boolean muted;
    /** Where the audio came from: {@link #SOURCE_RECORDING}, {@link #SOURCE_IMPORT}, {@link #SOURCE_REAMP} or {@link #SOURCE_DI}. */
    public String source = SOURCE_IMPORT;
    /** Name of the tone a recorded or re-amped take was made with ("" when unknown). */
    public String tone = "";

    /** Timeline position of the end of the clip. */
    public double end() { return start + length; }

    public boolean hasDi() { return diFile != null && !diFile.isBlank(); }

    public boolean inTakeGroup() { return takeGroup != null && !takeGroup.isBlank(); }

    /** An exact copy, including the id. */
    public Clip copy() {
        Clip c = new Clip();
        c.assign(this);
        return c;
    }

    /** Makes this clip equal to {@code other} in every field, including the id. */
    public void assign(Clip other) {
        id = other.id;
        name = other.name;
        file = other.file;
        diFile = other.diFile;
        start = other.start;
        offset = other.offset;
        length = other.length;
        fileDuration = other.fileDuration;
        gainDb = other.gainDb;
        fadeIn = other.fadeIn;
        fadeOut = other.fadeOut;
        takeGroup = other.takeGroup;
        takeNumber = other.takeNumber;
        muted = other.muted;
        source = other.source;
        tone = other.tone;
    }

    /** A copy with a new id. */
    public Clip duplicate() {
        Clip c = copy();
        c.id = UUID.randomUUID().toString();
        return c;
    }
}
