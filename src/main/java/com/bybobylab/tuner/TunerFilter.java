package com.bybobylab.tuner;

import com.bybobylab.audio.AudioTypes.TunerReading;
import java.util.Arrays;
import java.util.Optional;

/**
 * Turns the raw readings the tuner gets 30 times a second into a steady display: unclear readings are
 * ignored, the median of the last few readings hides single wrong ones (an octave jump while a string is
 * plucked), a new note must be heard twice before the display jumps to it, and the last note stays on
 * screen (dimmed) for a moment after the string is muted.
 */
public final class TunerFilter {
    // 0.70: a real guitar into the Swissonic (2026-12-04) gave correct E2 readings at clarity 0.70 - 0.84
    // for seconds at a time; 0.85 blanked the display while the string was ringing.
    public static final double MIN_CLARITY = 0.70;
    public static final long HOLD_MILLIS = 900;

    /** What to show: the smoothed frequency, and whether it is being heard right now (false = held). */
    public record Display(double hz, boolean live) {}

    private final double[] window = new double[5];
    private int count, next;
    private double smoothed, candidate;
    private long lastAt;

    public Optional<Display> feed(TunerReading r, long nowMillis) {
        if (r != null && r.hasPitch() && r.clarity() >= MIN_CLARITY) {
            if (count > 0 && Math.abs(Notes.cents(r.hz(), median())) > 80) {
                // a different note: accept it once two readings agree on it
                if (candidate > 0 && Math.abs(Notes.cents(r.hz(), candidate)) < 50) {
                    reset();
                    push(candidate);
                    push(r.hz());
                    smoothed = median();
                    lastAt = nowMillis;
                    return Optional.of(new Display(smoothed, true));
                }
                candidate = r.hz();
                return count > 0 ? Optional.of(new Display(smoothed, nowMillis - lastAt <= 150)) : Optional.empty();
            }
            candidate = 0;
            push(r.hz());
            double m = median();
            smoothed = count <= 1 || Math.abs(Notes.cents(m, smoothed)) > 25 ? m : smoothed * Math.pow(m / smoothed, 0.35);
            lastAt = nowMillis;
            return Optional.of(new Display(smoothed, true));
        }
        if (count > 0 && nowMillis - lastAt <= HOLD_MILLIS) return Optional.of(new Display(smoothed, false));
        reset();
        return Optional.empty();
    }

    public void reset() {
        count = next = 0;
        candidate = 0;
    }

    private void push(double hz) {
        window[next] = hz;
        next = (next + 1) % window.length;
        count = Math.min(count + 1, window.length);
    }

    private double median() {
        double[] v = Arrays.copyOf(window, count);  // after a reset the ring fills from index 0, so the first `count` are valid
        Arrays.sort(v);
        return v[v.length / 2];
    }
}
