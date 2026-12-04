package com.bybobylab.audio;

/**
 * Indices into the meter array returned by {@link AudioEngine#readMeters(float[])}. Peak values are linear
 * (1.0 = full scale) and are "maximum since the previous read"; clip flags latch until read.
 */
public final class Meters {
    private Meters() {}

    public static final int COUNT = 128;
    public static final int INPUT_PEAK = 0;       // guitar input after input gain
    public static final int INPUT_RMS = 1;
    public static final int INPUT_CLIP = 2;       // 1 when the input reached full scale
    public static final int RAW_INPUT_PEAK = 3;   // guitar input before input gain (what the converter sees)
    public static final int GUITAR_L = 4;         // rig output after guitar volume
    public static final int GUITAR_R = 5;
    public static final int MUSIC_L = 6;
    public static final int MUSIC_R = 7;
    public static final int SESSION_L = 8;
    public static final int SESSION_R = 9;
    public static final int MASTER_L = 10;
    public static final int MASTER_R = 11;
    public static final int MASTER_CLIP = 12;     // 1 when the master bus exceeded full scale before the limiter
    public static final int LIMITER_DB = 13;      // gain reduction of the output limiter in dB (0 or negative)
    public static final int CPU_LOAD = 14;        // fraction of the audio buffer period spent processing
    public static final int DROPOUTS = 15;        // half-second windows in which the stream lost audio time, since the device was opened
    public static final int AMP_ACTIVITY = 16;    // peak arriving at the amplifier
    public static final int SLOT_ACTIVITY = 32;   // 32 values: peak arriving at each pedal
    public static final int TRACK_PEAKS = 64;     // 64 values: output peak of each session track

    /** Converts a linear level to dBFS, floored at -120. */
    public static double toDb(double linear) { return linear <= 1.0e-6 ? -120.0 : 20.0 * Math.log10(linear); }
}
