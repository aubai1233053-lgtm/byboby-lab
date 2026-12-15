package com.bybobylab.audio;

import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.BackendInfo;
import com.bybobylab.audio.AudioTypes.DeviceConfig;
import com.bybobylab.audio.AudioTypes.DrumState;
import com.bybobylab.audio.AudioTypes.LooperState;
import com.bybobylab.audio.AudioTypes.FileProbe;
import com.bybobylab.audio.AudioTypes.MusicOpenResult;
import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.audio.AudioTypes.OpenResult;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.AudioTypes.RecordStartResult;
import com.bybobylab.audio.AudioTypes.SessionLoadResult;
import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.audio.AudioTypes.TunerReading;
import java.nio.file.Path;
import java.util.List;

/**
 * The application's view of the audio engine. Implemented by {@link NativeAudioEngine} (JNI) and by
 * {@link NullAudioEngine} (no audio; used when the native library is missing and in unit tests).
 *
 * <p><b>Threading.</b> Every method is thread-safe. Methods documented as <em>blocking</em> perform
 * device or file I/O and must be called from a worker thread - use
 * {@link com.bybobylab.core.AppExecutors#audioControl()} so that calls stay ordered. All other methods
 * return immediately and may be called from the JavaFX application thread (knob drags, meters).
 *
 * <p><b>Signal paths.</b> The engine runs four independent paths that only meet at the master bus:
 * guitar (input &rarr; rig), music (file &rarr; EQ), session (multitrack clips), the metronome, and the
 * practice drums and looper. The tuner only listens to the guitar input.

 * Music and session audio never pass through the guitar rig, and the recorder only sees the guitar.
 */
public interface AudioEngine extends AutoCloseable {

    /** True when real audio is available (the native library loaded). */
    boolean isAvailable();

    /** Why audio is unavailable, or "". */
    String unavailableReason();

    EngineDescription description();

    // ------------------------------------------------------------------ devices
    /** Blocking. Enumerates every backend and its devices. */
    List<BackendInfo> listDevices();

    /** Blocking. Closes the current stream and opens the requested one. Nothing is substituted on failure. */
    OpenResult openDevice(DeviceConfig config);

    /** Blocking. */
    void closeDevice();

    AudioStatus status();

    /** Opens the ASIO driver's own control panel; false when the open stream is not ASIO. */
    boolean showAsioControlPanel();

    // ------------------------------------------------------------------ global controls
    /** Selects which device input feeds the guitar path (0-based). */
    void setInputChannel(int channel);

    /** Selects the device output pair (0-based channels). */
    void setOutputChannels(int left, int right);

    void setInputGainDb(float db);

    /** Master output gain; -80 or lower mutes. */
    void setOutputGainDb(float db);

    /** Level of the processed guitar in the output (monitor level; does not affect recordings). */
    void setGuitarVolumeDb(float db);

    /** When off the guitar is still processed, metered and recordable, but not sent to the output. */
    void setMonitoring(boolean on);

    void setTempo(float bpm);

    void setMetronome(boolean on, int beatsPerBar, float volumeDb);

    /** Fills {@code out} (length {@link Meters#COUNT}) - see {@link Meters}. Cheap; call at display rate. */
    int readMeters(float[] out);

    /** Log-spaced spectrum in dB (-100..+6). source 0 = music path, 1 = master output. */
    int spectrum(int source, float[] out);

    // ------------------------------------------------------------------ guitar rig
    /**
     * Blocking. Replaces the live rig (structure change: pedals added, removed, reordered).
     * Returns "" on success, otherwise a warning (rig loaded with a fallback) or an error.
     */
    String setRig(String rigJson);

    void setSlotParam(int slot, int param, float value);

    void setSlotEnabled(int slot, boolean on);

    void setAmpEnabled(boolean on);

    void setAmpModel(int model);

    void setAmpParam(int param, float value);

    /** Blocking. Updates the cabinet of the live rig. Returns "" or an error. */
    String setCabinet(String cabJson);

    // ------------------------------------------------------------------ music
    /** Blocking. */
    MusicOpenResult musicOpen(Path file, boolean autoPlay, double startSeconds);

    /** Blocking. Pre-opens the track that follows without a gap; null clears it. */
    void musicQueueNext(Path file);

    void musicPlay();

    void musicPause();

    void musicStop();

    void musicClose();

    void musicSeek(double seconds);

    /** Linear gain 0..2. */
    void musicSetVolume(float linear);

    /** 0.25..2.0; with {@code preservePitch} the tempo changes and the pitch does not. */
    void musicSetSpeed(float rate, boolean preservePitch);

    void musicSetLoop(boolean on, double startSeconds, double endSeconds);

    /** Ten band gains in dB (-12..+12), see {@link EngineDescription#eqFrequencies()}. */
    void musicSetEq(boolean enabled, float preampDb, float[] gainsDb);

    MusicState musicState();

    // ------------------------------------------------------------------ session (multitrack)
    /** Blocking. Loads (or replaces) the session; decoded audio is cached between calls. */
    SessionLoadResult sessionLoad(String sessionJson);

    void sessionPlay();

    void sessionStop();

    void sessionSeek(double seconds);

    void sessionSetLoop(boolean on, double startSeconds, double endSeconds);

    /** Live mixer change for one track (gain linear 0..4, pan -1..1). */
    void sessionSetTrackMix(int track, float gain, float pan, boolean mute, boolean solo);

    SessionState sessionState();

    // ------------------------------------------------------------------ recording
    /** Blocking. */
    RecordStartResult recordStart(RecordRequest request);

    /** Blocking. */
    RecordResult recordStop();

    // ------------------------------------------------------------------ practice tools
    /** Analyses the last ~130 ms of the guitar input. Takes well under a millisecond; fine at display rate. */
    TunerReading tunerRead();

    /** While on, the live guitar is silent in the output; recordings and the looper still receive it. */
    void setTunerMute(boolean on);

    /** Practice drums. {@code pattern} indexes {@link EngineDescription#drums()}; they follow {@link #setTempo}. */
    void drumsSet(boolean on, int pattern, float volumeDb, boolean fills);

    DrumState drumsState();

    /** Blocking. Allocates the loop memory the first time (about 46 MB at 48 kHz). Returns "" or an error. */
    String looperEnable();

    /** One of the {@code LooperState.CMD_*} constants. */
    void looperCommand(int command);

    void looperSetLevelDb(float db);

    /** With sync on and the drums running, recording and playback start on bar lines and loops are whole bars. */
    void looperSetSync(boolean on);

    LooperState looperState();

    // ------------------------------------------------------------------ loopback latency measurement
    void startLatencyTest();

    /** Milliseconds; -1 while running, -2 no signal came back, -3 never started. */
    double latencyTestResultMs();

    // ------------------------------------------------------------------ offline (all blocking)
    OfflineResult renderSession(String sessionJson, Path out, int sampleRate, int bitDepth, double startSeconds, double endSeconds);

    OfflineResult reamp(Path input, String rigJson, Path out, int bitDepth);

    OfflineResult exportMp3(Path input, Path mp3, int kbps);

    /** min/max pairs, {@code buckets * 2} values; empty when the file cannot be read. */
    float[] computePeaks(Path file, int buckets);

    FileProbe probe(Path file);

    float offlineProgress();

    void cancelOffline();

    // ------------------------------------------------------------------ VST3 plugins
    // A plugin instance is identified by the id of the rig pedal it belongs to. It runs only in the live guitar
    // rig: a rig slot {"type":"plugin","instance":id} plays it once it is loaded. Everything here except
    // pluginHostingAvailable is blocking (the plugin's own thread does the work) - call it from a worker.
    // The defaults describe an engine without plugin hosting.

    /** True when this engine can host VST3 plugins. */
    default boolean pluginHostingAvailable() { return false; }

    /** Blocking. Lists the VST3 effects in the standard folders plus {@code extraPaths} (.vst3 files or folders). */
    default AudioTypes.PluginScan pluginScan(List<String> extraPaths) {
        return new AudioTypes.PluginScan(List.of(), List.of(), "This version of Byboby-lab cannot load plugins");
    }

    /** Blocking. Creates (or replaces) the instance {@code id}; {@code stateBase64} may be empty. */
    default AudioTypes.PluginLoadResult pluginLoad(String id, String path, String classId, String stateBase64) {
        return AudioTypes.PluginLoadResult.failed("This version of Byboby-lab cannot load plugins");
    }

    /** Blocking. Closes an instance and its window. */
    default void pluginUnload(String id) {}

    /** Blocking. The instance's complete settings as base64, "" when there is no such instance. */
    default String pluginGetState(String id) { return ""; }

    /** Blocking. Restores settings written by {@link #pluginGetState}; returns "" or an error. */
    default String pluginSetState(String id, String stateBase64) { return "This version of Byboby-lab cannot load plugins"; }

    /** Blocking. Opens the plugin's own window (or brings it to the front); returns "" or an error. */
    default String pluginShowEditor(String id) { return "This version of Byboby-lab cannot load plugins"; }

    /** Blocking. */
    default void pluginHideEditor(String id) {}

    /** Every loaded instance. */
    default List<AudioTypes.PluginInstanceStatus> pluginStatus() { return List.of(); }

    @Override
    void close();
}
