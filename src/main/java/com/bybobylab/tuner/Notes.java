package com.bybobylab.tuner;

/** Note names and the arithmetic between frequencies, notes and cents. */
public final class Notes {
    private Notes() {}

    private static final String[] SHARPS = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};
    private static final String[] FLATS = {"C", "D♭", "D", "E♭", "E", "F", "G♭", "G", "A♭", "A", "B♭", "B"};

    /** The lowest and highest reference pitch for A4 the tuner accepts. */
    public static final double MIN_REFERENCE = 430.0, MAX_REFERENCE = 450.0;

    /** "E", "C#" or "D♭" - without the octave. */
    public static String name(int midi, boolean flats) { return (flats ? FLATS : SHARPS)[Math.floorMod(midi, 12)]; }

    /** "E2": with the octave in scientific pitch notation (middle C = C4). */
    public static String nameWithOctave(int midi, boolean flats) { return name(midi, flats) + octave(midi); }

    public static int octave(int midi) { return Math.floorDiv(midi, 12) - 1; }

    /** Pitch class of a natural note letter (C = 0 ... B = 11). */
    static int pitchClass(char letter) {
        return switch (Character.toLowerCase(letter)) {
            case 'c' -> 0;
            case 'd' -> 2;
            case 'e' -> 4;
            case 'f' -> 5;
            case 'g' -> 7;
            case 'a' -> 9;
            case 'b' -> 11;
            default -> throw new IllegalArgumentException("Not a note letter: " + letter);
        };
    }

    public static double frequency(double midi, double a4) { return a4 * Math.pow(2.0, (midi - 69.0) / 12.0); }

    /** Fractional MIDI note number of a frequency. */
    public static double midi(double hz, double a4) { return 69.0 + 12.0 * Math.log(hz / a4) / Math.log(2.0); }

    /** Cents from {@code target} to {@code hz}; positive = sharp. */
    public static double cents(double hz, double target) { return 1200.0 * Math.log(hz / target) / Math.log(2.0); }

    public static double clampReference(double a4) {
        return Double.isFinite(a4) ? Math.max(MIN_REFERENCE, Math.min(MAX_REFERENCE, a4)) : 440.0;
    }
}
