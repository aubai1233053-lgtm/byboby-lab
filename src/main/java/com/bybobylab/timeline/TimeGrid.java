package com.bybobylab.timeline;

import java.util.Locale;

/**
 * The musical grid of a project: converts between seconds and bars / beats for a constant tempo and time
 * signature, and snaps times to the grid.
 *
 * @param tempo       beats per minute
 * @param beatsPerBar beats in one bar
 */
public record TimeGrid(double tempo, int beatsPerBar) {
    public TimeGrid {
        if (!(tempo > 0.0)) tempo = 120.0;
        if (beatsPerBar < 1) beatsPerBar = 4;
    }

    /** A position in bars and beats; {@code bar} and {@code beat} are 1-based, {@code fraction} is 0..1 of the beat. */
    public record BarBeat(int bar, int beat, double fraction) {}

    public double secondsPerBeat() { return 60.0 / tempo; }

    public double secondsPerBar() { return secondsPerBeat() * beatsPerBar; }

    /** Start time of a bar (1-based). */
    public double barStart(int bar) { return (bar - 1) * secondsPerBar(); }

    /** Grid spacing of a snap mode in seconds; 0 for {@link SnapMode#OFF}. */
    public double step(SnapMode mode) {
        return switch (mode == null ? SnapMode.OFF : mode) {
            case OFF -> 0.0;
            case BAR -> secondsPerBar();
            case BEAT -> secondsPerBeat();
            case HALF_BEAT -> secondsPerBeat() / 2.0;
            case QUARTER_BEAT -> secondsPerBeat() / 4.0;
            case SECOND -> 1.0;
            case TENTH -> 0.1;
        };
    }

    /** The grid position nearest to {@code seconds} (never negative); the time itself when snapping is off. */
    public double snap(double seconds, SnapMode mode) {
        double step = step(mode);
        if (step <= 0.0) return Math.max(0.0, seconds);
        return Math.max(0.0, Math.round(seconds / step) * step);
    }

    public BarBeat position(double seconds) {
        double beats = Math.max(0.0, seconds) / secondsPerBeat() + 1.0e-9;
        long whole = (long) Math.floor(beats);
        return new BarBeat((int) (whole / beatsPerBar) + 1, (int) (whole % beatsPerBar) + 1, Math.max(0.0, beats - whole));
    }

    /** "bar.beat.hundredths", for example "3.2.50". */
    public String format(double seconds) {
        BarBeat p = position(seconds);
        return String.format(Locale.ROOT, "%d.%d.%02d", p.bar(), p.beat(), Math.min(99, (int) Math.floor(p.fraction() * 100.0)));
    }
}
