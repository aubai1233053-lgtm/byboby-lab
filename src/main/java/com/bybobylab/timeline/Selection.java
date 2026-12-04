package com.bybobylab.timeline;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What is selected on the timeline: clips (by id, in the order they were selected), one track, and
 * optionally a time range. Changed through {@link Timeline}, which notifies its listeners.
 */
public final class Selection {
    final LinkedHashSet<String> clipIds = new LinkedHashSet<>();
    String trackId;
    boolean hasRange;
    double rangeStart, rangeEnd;

    /** Selected clip ids in selection order. */
    public List<String> clips() { return new ArrayList<>(clipIds); }

    public Set<String> clipSet() { return java.util.Collections.unmodifiableSet(clipIds); }

    public boolean isSelected(String clipId) { return clipIds.contains(clipId); }

    public boolean hasClips() { return !clipIds.isEmpty(); }

    /** The clip selected last (the one the inspector shows), or null. */
    public String primaryClip() {
        String last = null;
        for (String id : clipIds) last = id;
        return last;
    }

    /** The selected track id, or null. */
    public String trackId() { return trackId; }

    public boolean hasRange() { return hasRange; }

    public double rangeStart() { return rangeStart; }

    public double rangeEnd() { return rangeEnd; }

    public double rangeLength() { return hasRange ? rangeEnd - rangeStart : 0.0; }
}
