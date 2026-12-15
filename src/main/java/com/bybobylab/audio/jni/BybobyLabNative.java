package com.bybobylab.audio.jni;

/**
 * JNI entry points of the native audio engine ({@code bybobylab_audio.dll}).
 *
 * <p>The bridge is intentionally thin: primitives and JSON strings in, primitives and JSON strings
 * out. Application code never calls this class directly; it goes through
 * {@link com.bybobylab.audio.AudioEngine}. JSON layouts are documented in {@code docs/ENGINE_API.md}.
 *
 * <p>All methods are thread-safe. Methods marked <em>blocking</em> may take from milliseconds to
 * seconds (device I/O, file decoding) and must not be called on the JavaFX application thread.
 */
public final class BybobyLabNative {
    private BybobyLabNative() {}

    // ---- description and devices ----
    public static native String describe();
    /** Blocking. */
    public static native String listDevices();
    /** Blocking. */
    public static native String openDevice(String configJson);
    /** Blocking. */
    public static native void closeDevice();
    public static native String status();
    public static native boolean showAsioControlPanel();

    // ---- global controls ----
    public static native void setInputChannel(int channel);
    public static native void setOutputChannels(int left, int right);
    public static native void setInputGainDb(float db);
    public static native void setOutputGainDb(float db);
    public static native void setGuitarVolumeDb(float db);
    public static native void setMonitoring(boolean on);
    public static native void setTempo(float bpm);
    public static native void setMetronome(boolean on, int beatsPerBar, float volumeDb);
    public static native int readMeters(float[] out);
    public static native int spectrum(int source, float[] out);

    // ---- guitar rig ----
    /** Blocking (builds the rig, renders the cabinet impulse response). Returns "" or a warning/error. */
    public static native String setRig(String rigJson);
    public static native void setSlotParam(int slot, int param, float value);
    public static native void setSlotEnabled(int slot, boolean on);
    public static native void setAmpEnabled(boolean on);
    public static native void setAmpModel(int model);
    public static native void setAmpParam(int param, float value);
    /** Blocking. Returns "" or an error. */
    public static native String setCabinet(String cabJson);

    // ---- music ----
    /** Blocking. */
    public static native String musicOpen(String path, boolean autoPlay, double startSeconds);
    /** Blocking. An empty path clears the queued track. */
    public static native void musicQueueNext(String path);
    public static native void musicPlay();
    public static native void musicPause();
    public static native void musicStop();
    public static native void musicClose();
    public static native void musicSeek(double seconds);
    public static native void musicSetVolume(float linear);
    public static native void musicSetSpeed(float rate, boolean preservePitch);
    public static native void musicSetLoop(boolean on, double startSeconds, double endSeconds);
    public static native void musicSetEq(boolean enabled, float preampDb, float[] gainsDb);
    /** out: [state, position s, duration s, track serial, underruns, hasQueuedNext]. */
    public static native void musicState(double[] out);

    // ---- session ----
    /** Blocking (decodes every referenced file). */
    public static native String sessionLoad(String sessionJson);
    public static native void sessionPlay();
    public static native void sessionStop();
    public static native void sessionSeek(double seconds);
    public static native void sessionSetLoop(boolean on, double startSeconds, double endSeconds);
    public static native void sessionSetTrackMix(int track, float gain, float pan, boolean mute, boolean solo);
    /** out: [playing, position s, record state, count-in remaining s, recorded s, session length s]. */
    public static native void sessionState(double[] out);

    // ---- recording ----
    /** Blocking. */
    public static native String recordStart(String configJson);
    /** Blocking. */
    public static native String recordStop();

    // ---- loopback latency measurement ----
    // ---- practice tools ----
    /** out: [frequency Hz (0 = none), clarity 0..1, level dBFS]. */
    public static native void tunerRead(double[] out);
    public static native void setTunerMute(boolean on);
    public static native void drumsSet(boolean on, int pattern, float volumeDb, boolean fills);
    /** out: [running, pattern, bar, beat, beats per bar, steps per beat]. */
    public static native void drumsState(double[] out);
    /** Blocking (allocates the loop memory). Returns "" or an error. */
    public static native String looperEnable();
    public static native void looperCommand(int command);
    public static native void looperSetLevelDb(float db);
    public static native void looperSetSync(boolean on);
    /** out: [state, position s, length s, undo state, waiting, recorded s, capacity s, undo being applied]. */
    public static native void looperState(double[] out);

    public static native void startLatencyTest();

    public static native double latencyTestResult();

    // ---- offline (all blocking) ----
    public static native String renderSession(String sessionJson, String outPath, int sampleRate, int bitDepth, double startSeconds, double endSeconds);
    public static native String reamp(String inputPath, String rigJson, String outPath, int bitDepth);
    public static native String exportMp3(String inputPath, String mp3Path, int kbps);
    public static native float[] computePeaks(String path, int buckets);
    public static native String probe(String path);
    public static native float offlineProgress();
    public static native void cancelOffline();

    // ---- VST3 plugins (blocking, except pluginHostingCompiled) ----
    public static native boolean pluginHostingCompiled();
    public static native String pluginScan(String extraPathsJson);
    public static native String pluginLoad(String id, String path, String classId, String stateBase64);
    public static native void pluginUnload(String id);
    public static native String pluginGetState(String id);
    public static native String pluginSetState(String id, String stateBase64);
    public static native String pluginShowEditor(String id);
    public static native void pluginHideEditor(String id);
    public static native String pluginStatus();

    public static native void shutdown();
}
