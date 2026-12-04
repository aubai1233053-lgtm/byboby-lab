package com.bybobylab.library;

import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Derives tags from a file name when a file carries none. Understands the common layouts
 * "Artist - Title", "07 Title", "7 - Title", "07. Artist - Title" and "Artist - Album - 07 - Title";
 * underscores are treated as spaces. Anything else becomes the title unchanged.
 */
public final class FileNameParser {
    // "07 - Title", "7. Title", "07 Title" - a bare number followed by a space only counts when it is zero-padded,
    // so that titles such as "21 Guns" stay intact
    private static final Pattern LEADING_NUMBER = Pattern.compile("^(?:(\\d{1,3})\\s*[-.)]\\s+|(0\\d{1,2})\\s+)(.+)$");
    private static final Pattern SEPARATOR = Pattern.compile("\\s+-\\s+");

    private FileNameParser() {}

    /** The file name without its extension. */
    public static String baseName(Path file) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** The lower-case extension without the dot, "" when there is none. */
    public static String extension(Path file) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    public static TrackTags parse(Path file) {
        String base = baseName(file).replace('_', ' ').strip();
        if (base.isEmpty()) return new TrackTags(file.toString(), "", "", "", "", 0, 0);
        String artist = "", album = "", title;
        int number = 0;

        Matcher numbered = LEADING_NUMBER.matcher(base);
        String rest = base;
        if (numbered.matches()) {
            number = Integer.parseInt(numbered.group(1) != null ? numbered.group(1) : numbered.group(2));
            rest = numbered.group(3).strip();
        }
        String[] parts = SEPARATOR.split(rest);
        if (parts.length >= 4 && parts[2].strip().matches("\\d{1,3}")) {         // Artist - Album - 07 - Title
            artist = parts[0];
            album = parts[1];
            number = Integer.parseInt(parts[2].strip());
            title = join(parts, 3);
        } else if (parts.length >= 2) {                                            // Artist - Title
            artist = parts[0];
            title = join(parts, 1);
        } else {
            title = rest;
        }
        if (title.isBlank()) title = base;
        return new TrackTags(title, artist, album, "", "", number, 0);
    }

    private static String join(String[] parts, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < parts.length; i++) {
            if (i > from) b.append(" - ");
            b.append(parts[i].strip());
        }
        return b.toString();
    }
}
