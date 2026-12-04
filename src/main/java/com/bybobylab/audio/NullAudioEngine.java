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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An engine that produces no sound. It keeps just enough state (transport, positions, the last rig and
 * session it was given) for the rest of the application to run and for unit tests to observe what
 * services ask the engine to do. Used when the native library cannot be loaded - the application then
 * says so prominently instead of pretending to play audio.
 */
public final class NullAudioEngine implements AudioEngine {
    private final EngineDescription description;
    private final String reason;
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    private volatile Path musicFile, queuedNext;
    private volatile int musicState = MusicState.STOPPED;
    private volatile double musicPosition, musicDuration = 180.0, simulatedDuration = 180.0;
    private volatile int serial;
    private volatile String lastRig = "", lastSession = "", lastCabinet = "";
    private volatile boolean sessionPlaying;
    private volatile double sessionPosition, sessionLength;
    private volatile int recordState;
    private volatile RecordRequest recordRequest;
    private volatile DeviceConfig openConfig;

    public NullAudioEngine(String reason) {
        this.description = EngineDescription.bundled();
        this.reason = reason == null ? "" : reason;
    }

    public NullAudioEngine() { this("Audio engine not loaded"); }

    // ---- observation and simulation helpers for tests ----
    /** Names of the calls received, in order (for example "musicOpen", "setRig"). */
    public List<String> calls() { synchronized (calls) { return new ArrayList<>(calls); } }

    public String lastRig() { return lastRig; }

    public String lastSession() { return lastSession; }

    public String lastCabinet() { return lastCabinet; }

    public Path queuedNext() { return queuedNext; }

    public Path musicFile() { return musicFile; }

    public RecordRequest lastRecordRequest() { return recordRequest; }

    /** Duration reported for files opened from now on. */
    public void setSimulatedDuration(double seconds) { simulatedDuration = seconds; }

    /** Moves the music position forward as playback would. */
    public void simulateMusicAdvance(double seconds) {
        if (musicState == MusicState.PLAYING) musicPosition = Math.min(musicDuration, musicPosition + seconds);
    }

    /** Emulates the current track finishing: continues with the queued track, or ends. */
    public void simulateTrackEnd() {
        if (queuedNext != null) {
            musicFile = queuedNext;
            queuedNext = null;
            musicPosition = 0;
            serial++;
        } else {
            musicPosition = musicDuration;
            musicState = MusicState.ENDED;
        }
    }

    public void simulateSessionAdvance(double seconds) { if (sessionPlaying) sessionPosition += seconds; }

    private volatile boolean simulateRecording;
    private volatile RecordResult nextRecordResult;
    private volatile double recordStartPosition;

    /**
     * When enabled, {@link #recordStart} succeeds (as if a device with an input were running) and
     * {@link #recordStop} returns a result and creates small silent WAV files at the requested paths.
     * Off by default, so that code paths for "recording is impossible" stay testable.
     */
    public void setSimulateRecording(boolean on) { simulateRecording = on; }

    /** The result the next simulated {@link #recordStop} returns (otherwise a one-second take is reported). */
    public void setNextRecordResult(RecordResult result) { nextRecordResult = result; }

    private static void writeSilentWav(Path file) {
        if (file == null) return;
        try {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44 + 96).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            b.put("RIFF".getBytes()).putInt(36 + 96).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                    .putInt(48000).putInt(96000).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(96);
            if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
            Files.write(file, b.array());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void log(String call) { calls.add(call); }

    // ---- AudioEngine ----
    @Override public boolean isAvailable() { return false; }

    @Override public String unavailableReason() { return reason; }

    @Override public EngineDescription description() { return description; }

    @Override public List<BackendInfo> listDevices() { log("listDevices"); return List.of(); }

    @Override
    public OpenResult openDevice(DeviceConfig config) {
        log("openDevice");
        openConfig = config;
        return new OpenResult(false, reason.isEmpty() ? "The audio engine is not available" : reason);
    }

    @Override public void closeDevice() { log("closeDevice"); openConfig = null; }

    @Override public AudioStatus status() { return AudioStatus.stopped(); }

    @Override public boolean showAsioControlPanel() { return false; }

    @Override public void setInputChannel(int channel) { log("setInputChannel"); }

    @Override public void setOutputChannels(int left, int right) { log("setOutputChannels"); }

    @Override public void setInputGainDb(float db) { log("setInputGainDb"); }

    @Override public void setOutputGainDb(float db) { log("setOutputGainDb"); }

    @Override public void setGuitarVolumeDb(float db) { log("setGuitarVolumeDb"); }

    @Override public void setMonitoring(boolean on) { log("setMonitoring"); }

    @Override public void setTempo(float bpm) { log("setTempo"); }

    @Override public void setMetronome(boolean on, int beatsPerBar, float volumeDb) { log("setMetronome"); }

    @Override public int readMeters(float[] out) { java.util.Arrays.fill(out, 0f); return Math.min(out.length, Meters.COUNT); }

    @Override public int spectrum(int source, float[] out) { java.util.Arrays.fill(out, -100f); return out.length; }

    @Override public String setRig(String rigJson) { log("setRig"); lastRig = rigJson; return ""; }

    @Override public void setSlotParam(int slot, int param, float value) { log("setSlotParam"); }

    @Override public void setSlotEnabled(int slot, boolean on) { log("setSlotEnabled"); }

    @Override public void setAmpEnabled(boolean on) { log("setAmpEnabled"); }

    @Override public void setAmpModel(int model) { log("setAmpModel"); }

    @Override public void setAmpParam(int param, float value) { log("setAmpParam"); }

    @Override public String setCabinet(String cabJson) { log("setCabinet"); lastCabinet = cabJson; return ""; }

    @Override
    public MusicOpenResult musicOpen(Path file, boolean autoPlay, double startSeconds) {
        log("musicOpen");
        if (file == null || !Files.isRegularFile(file)) return new MusicOpenResult(false, "File not found: " + file, 0, 0);
        musicFile = file;
        queuedNext = null;
        musicDuration = simulatedDuration;
        musicPosition = Math.max(0, Math.min(startSeconds, musicDuration));
        musicState = autoPlay ? MusicState.PLAYING : MusicState.PAUSED;
        serial++;
        return new MusicOpenResult(true, "", musicDuration, 2);
    }

    @Override public void musicQueueNext(Path file) { log("musicQueueNext"); queuedNext = file; }

    @Override
    public void musicPlay() {
        log("musicPlay");
        if (musicFile == null) return;
        if (musicState == MusicState.ENDED) musicPosition = 0;
        musicState = MusicState.PLAYING;
    }

    @Override public void musicPause() { log("musicPause"); if (musicState == MusicState.PLAYING) musicState = MusicState.PAUSED; }

    @Override public void musicStop() { log("musicStop"); musicState = MusicState.STOPPED; musicPosition = 0; }

    @Override public void musicClose() { log("musicClose"); musicFile = null; queuedNext = null; musicState = MusicState.STOPPED; musicPosition = 0; }

    @Override
    public void musicSeek(double seconds) {
        log("musicSeek");
        musicPosition = Math.max(0, Math.min(seconds, musicDuration));
        if (musicState == MusicState.ENDED) musicState = MusicState.PAUSED;
    }

    @Override public void musicSetVolume(float linear) { log("musicSetVolume"); }

    @Override public void musicSetSpeed(float rate, boolean preservePitch) { log("musicSetSpeed"); }

    @Override public void musicSetLoop(boolean on, double startSeconds, double endSeconds) { log("musicSetLoop"); }

    @Override public void musicSetEq(boolean enabled, float preampDb, float[] gainsDb) { log("musicSetEq"); }

    @Override
    public MusicState musicState() {
        return new MusicState(musicState, musicPosition, musicFile == null ? 0 : musicDuration, serial, 0, queuedNext != null);
    }

    @Override
    public SessionLoadResult sessionLoad(String sessionJson) {
        log("sessionLoad");
        lastSession = sessionJson;
        return new SessionLoadResult(true, "", "", sessionLength);
    }

    @Override public void sessionPlay() { log("sessionPlay"); sessionPlaying = true; }

    @Override public void sessionStop() { log("sessionStop"); sessionPlaying = false; }

    @Override public void sessionSeek(double seconds) { log("sessionSeek"); sessionPosition = Math.max(0, seconds); }

    @Override public void sessionSetLoop(boolean on, double startSeconds, double endSeconds) { log("sessionSetLoop"); }

    @Override public void sessionSetTrackMix(int track, float gain, float pan, boolean mute, boolean solo) { log("sessionSetTrackMix"); }

    @Override
    public SessionState sessionState() { return new SessionState(sessionPlaying, sessionPosition, recordState, 0, 0, sessionLength); }

    @Override
    public RecordStartResult recordStart(RecordRequest request) {
        log("recordStart");
        if (!simulateRecording) return new RecordStartResult(false, reason.isEmpty() ? "The audio engine is not available" : reason, false, 0);
        recordRequest = request;
        recordState = request.countInBeats() > 0 ? 1 : 2;
        recordStartPosition = request.withTransport() ? Math.max(sessionPosition, Math.max(0, request.punchIn())) : 0;
        if (request.withTransport() && request.countInBeats() == 0) sessionPlaying = true;
        return new RecordStartResult(true, "", request.diStereo(), 48000);
    }

    @Override
    public RecordResult recordStop() {
        log("recordStop");
        boolean wasRecording = recordState != 0;
        recordState = 0;
        RecordRequest q = recordRequest;
        if (!simulateRecording || !wasRecording || q == null) {
            return new RecordResult(false, "No recording is in progress", null, null, 0, 0, 0, 0, 0, false, List.of(), 0);
        }
        if (q.withTransport()) sessionPlaying = false;
        writeSilentWav(q.diPath());
        writeSilentWav(q.processedPath());
        RecordResult preset = nextRecordResult;
        nextRecordResult = null;
        if (preset != null) return preset;
        return new RecordResult(true, "", q.diPath(), q.processedPath(), 48000, 48000.0, 1.0, recordStartPosition, 0.01, false, List.of(), 0);
    }

    // ---- practice tools: kept as state so that services can be tested ----
    private volatile boolean tunerMute, drumsOn, drumsFills, looperSync = true;
    private volatile int drumsPattern;
    private volatile float drumsDb, looperDb;
    private volatile TunerReading tunerReading = TunerReading.NONE;
    private volatile boolean looperMemory;
    private volatile int looperStateValue = LooperState.EMPTY, looperUndo;
    private volatile double looperLength;

    /** What {@link #tunerRead} returns from now on. */
    public void setSimulatedTunerReading(TunerReading reading) { tunerReading = reading == null ? TunerReading.NONE : reading; }

    public boolean tunerMuted() { return tunerMute; }

    public boolean drumsOn() { return drumsOn; }

    public int drumsPattern() { return drumsPattern; }

    public float drumsDb() { return drumsDb; }

    public boolean drumsFills() { return drumsFills; }

    public float looperDb() { return looperDb; }

    public boolean looperSync() { return looperSync; }

    @Override public TunerReading tunerRead() { return tunerReading; }

    @Override public void setTunerMute(boolean on) { log("setTunerMute"); tunerMute = on; }

    @Override
    public void drumsSet(boolean on, int pattern, float volumeDb, boolean fills) {
        log("drumsSet");
        drumsOn = on;
        drumsPattern = pattern;
        drumsDb = volumeDb;
        drumsFills = fills;
    }

    @Override
    public DrumState drumsState() {
        var list = description.drums();
        int beats = pattern(list) == null ? 4 : pattern(list).beatsPerBar(), steps = pattern(list) == null ? 2 : pattern(list).stepsPerBeat();
        return new DrumState(drumsOn, drumsPattern, 0, 0, beats, steps);
    }

    private EngineDescription.DrumPatternDesc pattern(List<EngineDescription.DrumPatternDesc> list) {
        return drumsPattern >= 0 && drumsPattern < list.size() ? list.get(drumsPattern) : null;
    }

    /** Succeeds (as a running engine would) so that the looper's controls can be tested. */
    @Override public String looperEnable() { log("looperEnable"); looperMemory = true; return ""; }

    /** A simplified looper: every command takes effect at once and a recording is one second long. */
    @Override
    public void looperCommand(int command) {
        log("looperCommand");
        if (!looperMemory) return;
        int s = looperStateValue;
        switch (command) {
            case LooperState.CMD_PRESS -> {
                if (s == LooperState.EMPTY) looperStateValue = LooperState.RECORDING;
                else if (s == LooperState.RECORDING) { looperStateValue = LooperState.PLAYING; looperLength = 1.0; }
                else if (s == LooperState.PLAYING) looperStateValue = LooperState.OVERDUBBING;
                else if (s == LooperState.OVERDUBBING) { looperStateValue = LooperState.PLAYING; looperUndo = 1; }
                else if (s == LooperState.STOPPED) looperStateValue = LooperState.PLAYING;
            }
            case LooperState.CMD_STOP -> {
                if (s == LooperState.RECORDING) looperLength = 1.0;
                if (s != LooperState.EMPTY) looperStateValue = LooperState.STOPPED;
            }
            case LooperState.CMD_CLEAR -> { looperStateValue = LooperState.EMPTY; looperLength = 0; looperUndo = 0; }
            case LooperState.CMD_UNDO -> {
                if (s == LooperState.OVERDUBBING) { looperStateValue = LooperState.PLAYING; looperUndo = 1; }
                if (looperUndo != 0) looperUndo = looperUndo == 1 ? 2 : 1;
            }
            default -> { }
        }
    }

    @Override public void looperSetLevelDb(float db) { log("looperSetLevelDb"); looperDb = db; }

    @Override public void looperSetSync(boolean on) { log("looperSetSync"); looperSync = on; }

    @Override
    public LooperState looperState() {
        if (!looperMemory) return LooperState.UNAVAILABLE;
        return new LooperState(looperStateValue, 0, looperLength, looperUndo, 0, looperStateValue == LooperState.RECORDING ? 0.5 : 0, 60, false);
    }

    @Override public void startLatencyTest() { log("startLatencyTest"); }

    @Override public double latencyTestResultMs() { return -3; }

    @Override
    public OfflineResult renderSession(String sessionJson, Path out, int sampleRate, int bitDepth, double startSeconds, double endSeconds) {
        log("renderSession");
        return new OfflineResult(false, unavailable(), out, 0, 0, "");
    }

    @Override
    public OfflineResult reamp(Path input, String rigJson, Path out, int bitDepth) {
        log("reamp");
        return new OfflineResult(false, unavailable(), out, 0, 0, "");
    }

    @Override
    public OfflineResult exportMp3(Path input, Path mp3, int kbps) {
        log("exportMp3");
        return new OfflineResult(false, unavailable(), mp3, 0, 0, "");
    }

    @Override public float[] computePeaks(Path file, int buckets) { return new float[0]; }

    @Override public FileProbe probe(Path file) { return new FileProbe(false, unavailable(), 0, 0, 0, 0); }

    @Override public float offlineProgress() { return 0; }

    @Override public void cancelOffline() { log("cancelOffline"); }

    @Override public void close() { log("close"); }

    private String unavailable() { return reason.isEmpty() ? "The audio engine is not available" : reason; }
}
