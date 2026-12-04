package com.bybobylab.library;

import java.util.ArrayList;
import java.util.List;

/**
 * The lyrics of a track: either plain text lines, or lines with a start time (from an .lrc file) that the
 * player highlights as the song progresses.
 *
 * @param lines  the lines in display order; for synchronised lyrics sorted by ascending time
 * @param synced true when every line carries a meaningful {@link Line#seconds()}
 * @param source where the lyrics came from, for display ("song.lrc", "song.txt", "embedded tag"); "" when empty
 */
public record Lyrics(List<Line> lines, boolean synced, String source) {

    /** One line; {@code seconds} is the moment it starts being sung (0 for plain lyrics). */
    public record Line(double seconds, String text) {}

    public static final Lyrics NONE = new Lyrics(List.of(), false, "");

    public Lyrics {
        lines = List.copyOf(lines);
        source = source == null ? "" : source;
    }

    /** Plain, untimed lyrics from a block of text. */
    public static Lyrics plain(String text, String source) {
        if (text == null || text.isBlank()) return NONE;
        List<Line> lines = new ArrayList<>();
        for (String line : text.strip().split("\\R", -1)) lines.add(new Line(0, line.strip()));
        return new Lyrics(lines, false, source);
    }

    public boolean isEmpty() { return lines.isEmpty(); }

    /**
     * Index of the line being sung at {@code positionSeconds}: the last line whose time has been reached.
     * -1 before the first line, and always -1 for lyrics that are not synchronised.
     */
    public int lineAt(double positionSeconds) {
        if (!synced || lines.isEmpty()) return -1;
        int low = 0, high = lines.size() - 1, found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).seconds() <= positionSeconds) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return found;
    }
}
