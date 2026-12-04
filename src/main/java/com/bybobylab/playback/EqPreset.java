package com.bybobylab.playback;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A named equalizer curve.
 *
 * @param name     display name, unique among all presets (case-insensitive)
 * @param preampDb gain applied before the bands, in dB
 * @param gainsDb  one gain per band in dB, lowest band first
 * @param builtIn  true for the factory presets, which cannot be renamed or deleted
 */
public record EqPreset(String name, double preampDb, List<Double> gainsDb, boolean builtIn) {

    public EqPreset {
        gainsDb = List.copyOf(gainsDb);
    }

    static EqPreset builtIn(String name, double preampDb, double... gains) {
        List<Double> list = new ArrayList<>(gains.length);
        for (double g : gains) list.add(g);
        return new EqPreset(name, preampDb, list, true);
    }

    /** The band gains as an array of exactly {@code bands} values (missing bands are 0 dB). */
    public double[] gains(int bands) {
        double[] out = new double[bands];
        for (int i = 0; i < bands && i < gainsDb.size(); i++) out[i] = gainsDb.get(i);
        return out;
    }

    /** Comma-separated dB values with one decimal, as stored in the settings and the database: "4.5,3.0,...". */
    public static String formatGains(double[] gains) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < gains.length; i++) {
            if (i > 0) b.append(',');
            b.append(String.format(Locale.ROOT, "%.1f", gains[i]));
        }
        return b.toString();
    }

    /**
     * Parses {@link #formatGains} output into exactly {@code bands} values. Unreadable or missing values are
     * 0 dB, values are limited to +/- {@code limitDb}.
     */
    public static double[] parseGains(String text, int bands, double limitDb) {
        double[] out = new double[bands];
        if (text == null || text.isBlank()) return out;
        String[] parts = text.split(",");
        for (int i = 0; i < bands && i < parts.length; i++) {
            try {
                double v = Double.parseDouble(parts[i].strip());
                out[i] = Double.isFinite(v) ? Math.max(-limitDb, Math.min(limitDb, v)) : 0;
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }
}
