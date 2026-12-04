package com.bybobylab.tuner;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A guitar tuning: the notes of the six strings from the lowest (6th) to the highest (1st) string, as MIDI
 * note numbers (E2 = 40). The chromatic "tuning" has no strings: the tuner then shows the nearest note.
 */
public record Tuning(String id, String name, List<Integer> strings, boolean flats) {
    public static final String CHROMATIC = "chromatic";

    public static final List<Tuning> ALL = List.of(
            new Tuning("e-standard", "E standard", List.of(40, 45, 50, 55, 59, 64), false),
            new Tuning("eb-standard", "E♭ standard (half step down)", List.of(39, 44, 49, 54, 58, 63), true),
            new Tuning("d-standard", "D standard (whole step down)", List.of(38, 43, 48, 53, 57, 62), false),
            new Tuning("drop-d", "Drop D", List.of(38, 45, 50, 55, 59, 64), false),
            new Tuning("drop-csharp", "Drop C#", List.of(37, 44, 49, 54, 58, 63), false),
            new Tuning("drop-c", "Drop C", List.of(36, 43, 48, 53, 57, 62), false),
            new Tuning("drop-b", "Drop B", List.of(35, 42, 47, 52, 56, 61), false),
            new Tuning("drop-a", "Drop A", List.of(33, 40, 45, 50, 54, 59), false),
            new Tuning(CHROMATIC, "Chromatic (any note)", List.of(), false));

    public Tuning {
        strings = List.copyOf(strings);
    }

    public static Tuning standard() { return ALL.get(0); }

    public static Optional<Tuning> byId(String id) { return ALL.stream().filter(t -> t.id.equals(id)).findFirst(); }

    public boolean chromatic() { return strings.isEmpty(); }

    /** "E A D G B E", lowest string first. */
    public String noteList() {
        StringBuilder b = new StringBuilder();
        for (int midi : strings) b.append(b.length() == 0 ? "" : " ").append(Notes.name(midi, flats));
        return b.toString();
    }

    @Override public String toString() { return name; }

    // ------------------------------------------------------------------ reading a tuning from a preset description
    // "drop c#", "drop b", "drop db" - but not "drop down"
    private static final Pattern DROP = Pattern.compile("\\bdrop[- ]([a-g])(#|♯|b|♭)?(?![a-z0-9])");

    /**
     * The tuning a preset description asks for: "Tune to drop C# (...)", "E standard", "down a whole step
     * (D standard)", "half step down". Empty when the text names none.
     */
    public static Optional<Tuning> fromDescription(String text) {
        if (text == null || text.isBlank()) return Optional.empty();
        String t = text.toLowerCase(Locale.ROOT);
        Matcher m = DROP.matcher(t);
        if (m.find()) {
            int pc = Notes.pitchClass(m.group(1).charAt(0));
            String accidental = m.group(2);
            if (accidental != null) pc += accidental.equals("#") || accidental.equals("♯") ? 1 : -1;
            int pitchClass = Math.floorMod(pc, 12);
            return ALL.stream().filter(x -> x.id.startsWith("drop-") && Math.floorMod(x.strings.get(0), 12) == pitchClass).findFirst();
        }
        if (word(t, "d standard") || t.contains("whole step") || t.contains("whole-step")) return byId("d-standard");
        if (word(t, "eb standard") || word(t, "e♭ standard") || t.contains("half step") || t.contains("half-step")) return byId("eb-standard");
        if (word(t, "e standard") || t.contains("standard tuning")) return byId("e-standard");

        return Optional.empty();
    }

    /** {@code phrase} in {@code text} as whole words: "sound standard" is not "d standard". */
    private static boolean word(String text, String phrase) {
        for (int i = text.indexOf(phrase); i >= 0; i = text.indexOf(phrase, i + 1)) {
            int end = i + phrase.length();
            boolean startOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            boolean endOk = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (startOk && endOk) return true;
        }
        return false;
    }
}

