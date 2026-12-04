package com.bybobylab.library;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser for the LRC synchronised-lyrics format.
 * <ul>
 *   <li>time stamps {@code [mm:ss]}, {@code [mm:ss.xx]}, {@code [mm:ss.xxx]} and {@code [mm:ss:xx]}</li>
 *   <li>several stamps in front of one line ({@code [00:12.00][01:15.30]Chorus}) repeat that line</li>
 *   <li>{@code [offset:+/-milliseconds]} shifts every stamp (a positive value makes the lyrics appear earlier)</li>
 *   <li>other id tags ({@code [ar:]}, {@code [ti:]}, {@code [al:]}, {@code [by:]}, {@code [length:]}) are skipped</li>
 *   <li>enhanced word stamps {@code <mm:ss.xx>} inside a line are removed</li>
 * </ul>
 */
public final class LrcParser {
    private static final Pattern STAMP = Pattern.compile("^\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern OFFSET = Pattern.compile("^\\[offset\\s*:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);
    private static final Pattern ID_TAG = Pattern.compile("^\\[[A-Za-z#][A-Za-z0-9_#]*\\s*:[^\\]]*]\\s*$");
    private static final Pattern WORD_STAMP = Pattern.compile("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>");
    private static final char BYTE_ORDER_MARK = (char) 0xFEFF;  // left at the start of files saved as "UTF-8 with BOM"

    private LrcParser() {}

    /** True when the text contains at least one LRC time stamp at the start of a line. */
    public static boolean looksLikeLrc(String text) {
        if (text == null) return false;
        for (String line : text.split("\\R")) if (STAMP.matcher(line.strip()).find()) return true;
        return false;
    }

    /**
     * Parses LRC text. Lines without a time stamp are ignored (they cannot be placed); when the text has no
     * stamps at all the result is plain lyrics of the whole text.
     */
    public static Lyrics parse(String text, String source) {
        if (text == null || text.isBlank()) return Lyrics.NONE;
        if (!text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK) text = text.substring(1);
        double offsetSeconds = 0;
        List<Lyrics.Line> lines = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            Matcher offset = OFFSET.matcher(line);
            if (offset.find()) {
                offsetSeconds = Long.parseLong(offset.group(1)) / 1000.0;
                continue;
            }
            List<Double> stamps = new ArrayList<>();
            Matcher stamp = STAMP.matcher(line);
            while (stamp.find()) {
                stamps.add(seconds(stamp));
                line = line.substring(stamp.end()).stripLeading();
                stamp = STAMP.matcher(line);
            }
            if (stamps.isEmpty()) continue;   // id tag or free text
            String content = WORD_STAMP.matcher(line).replaceAll("").strip();
            for (double s : stamps) lines.add(new Lyrics.Line(s, content));
        }
        if (lines.isEmpty()) {
            StringBuilder plain = new StringBuilder();
            for (String raw : text.split("\\R")) if (!ID_TAG.matcher(raw.strip()).matches()) plain.append(raw).append('\n');
            return Lyrics.plain(plain.toString(), source);
        }
        final double shift = offsetSeconds;
        List<Lyrics.Line> shifted = new ArrayList<>(lines.size());
        for (Lyrics.Line l : lines) shifted.add(new Lyrics.Line(Math.max(0, l.seconds() - shift), l.text()));
        shifted.sort(Comparator.comparingDouble(Lyrics.Line::seconds));  // stable: equal stamps keep file order
        return new Lyrics(shifted, true, source);
    }

    private static double seconds(Matcher m) {
        double value = Integer.parseInt(m.group(1)) * 60.0 + Integer.parseInt(m.group(2));
        String fraction = m.group(3);
        if (fraction != null) value += Integer.parseInt(fraction) / Math.pow(10, fraction.length());
        return value;
    }
}
