package com.bybobylab.audio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

import com.bybobylab.audio.jni.BybobyLabNative;
import com.bybobylab.core.Json;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** {@link AudioEngine} backed by the native library. Create it only after {@link NativeLibrary#load()} succeeded. */
public final class NativeAudioEngine implements AudioEngine {
    private final EngineDescription description;
    private volatile boolean closed;

    public NativeAudioEngine() {
        if (!NativeLibrary.load()) throw new IllegalStateException("Native audio library is not available: " + NativeLibrary.failureReason());
        this.description = EngineDescription.parse(BybobyLabNative.describe());
    }

    @Override public boolean isAvailable() { return true; }

    @Override public String unavailableReason() { return ""; }

    @Override public EngineDescription description() { return description; }

    // ------------------------------------------------------------------ devices
    @Override
    public List<BackendInfo> listDevices() {
        JsonNode root = Json.parse(BybobyLabNative.listDevices());
        List<BackendInfo> list = new ArrayList<>();
        for (JsonNode b : root.path("backends")) list.add(Json.convert(b, BackendInfo.class));
        return list;
    }

    @Override
    public OpenResult openDevice(DeviceConfig config) {
        ObjectNode j = Json.object();
        j.put("backend", config.backend());
        j.put("inputId", config.inputId() == null ? "" : config.inputId());
        j.put("outputId", config.outputId() == null ? "" : config.outputId());
        j.put("exclusive", config.exclusive());
        j.put("sharedOutput", config.sharedOutput());
        j.put("sampleRate", config.sampleRate());
        j.put("bufferFrames", config.bufferFrames());
        JsonNode r = Json.parse(BybobyLabNative.openDevice(j.toString()));
        return new OpenResult(r.path("ok").asBoolean(false), r.path("error").asText(""));
    }

    @Override public void closeDevice() { BybobyLabNative.closeDevice(); }

    @Override
    public AudioStatus status() {
        if (closed) return AudioStatus.stopped();
        return Json.read(BybobyLabNative.status(), AudioStatus.class);
    }

    @Override public boolean showAsioControlPanel() { return BybobyLabNative.showAsioControlPanel(); }

    // ------------------------------------------------------------------ global controls
    @Override public void setInputChannel(int channel) { BybobyLabNative.setInputChannel(channel); }

    @Override public void setOutputChannels(int left, int right) { BybobyLabNative.setOutputChannels(left, right); }

    @Override public void setInputGainDb(float db) { BybobyLabNative.setInputGainDb(db); }

    @Override public void setOutputGainDb(float db) { BybobyLabNative.setOutputGainDb(db); }

    @Override public void setGuitarVolumeDb(float db) { BybobyLabNative.setGuitarVolumeDb(db); }

    @Override public void setMonitoring(boolean on) { BybobyLabNative.setMonitoring(on); }

    @Override public void setTempo(float bpm) { BybobyLabNative.setTempo(bpm); }

    @Override public void setMetronome(boolean on, int beatsPerBar, float volumeDb) { BybobyLabNative.setMetronome(on, beatsPerBar, volumeDb); }

    @Override public int readMeters(float[] out) { return closed ? 0 : BybobyLabNative.readMeters(out); }

    @Override public int spectrum(int source, float[] out) { return closed ? 0 : BybobyLabNative.spectrum(source, out); }

    // ------------------------------------------------------------------ rig
    @Override public String setRig(String rigJson) { return BybobyLabNative.setRig(rigJson); }

    @Override public void setSlotParam(int slot, int param, float value) { BybobyLabNative.setSlotParam(slot, param, value); }

    @Override public void setSlotEnabled(int slot, boolean on) { BybobyLabNative.setSlotEnabled(slot, on); }

    @Override public void setAmpEnabled(boolean on) { BybobyLabNative.setAmpEnabled(on); }

    @Override public void setAmpModel(int model) { BybobyLabNative.setAmpModel(model); }

    @Override public void setAmpParam(int param, float value) { BybobyLabNative.setAmpParam(param, value); }

    @Override public String setCabinet(String cabJson) { return BybobyLabNative.setCabinet(cabJson); }

    // ------------------------------------------------------------------ music
    @Override
    public MusicOpenResult musicOpen(Path file, boolean autoPlay, double startSeconds) {
        JsonNode r = Json.parse(BybobyLabNative.musicOpen(file.toAbsolutePath().toString(), autoPlay, startSeconds));
        return new MusicOpenResult(r.path("ok").asBoolean(false), r.path("error").asText(""), r.path("seconds").asDouble(0), r.path("channels").asInt(0));
    }

    @Override public void musicQueueNext(Path file) { BybobyLabNative.musicQueueNext(file == null ? "" : file.toAbsolutePath().toString()); }

    @Override public void musicPlay() { BybobyLabNative.musicPlay(); }

    @Override public void musicPause() { BybobyLabNative.musicPause(); }

    @Override public void musicStop() { BybobyLabNative.musicStop(); }

    @Override public void musicClose() { BybobyLabNative.musicClose(); }

    @Override public void musicSeek(double seconds) { BybobyLabNative.musicSeek(seconds); }

    @Override public void musicSetVolume(float linear) { BybobyLabNative.musicSetVolume(linear); }

    @Override public void musicSetSpeed(float rate, boolean preservePitch) { BybobyLabNative.musicSetSpeed(rate, preservePitch); }

    @Override public void musicSetLoop(boolean on, double startSeconds, double endSeconds) { BybobyLabNative.musicSetLoop(on, startSeconds, endSeconds); }

    @Override public void musicSetEq(boolean enabled, float preampDb, float[] gainsDb) { BybobyLabNative.musicSetEq(enabled, preampDb, gainsDb); }

    @Override
    public MusicState musicState() {
        double[] v = new double[6];
        if (!closed) BybobyLabNative.musicState(v);
        return new MusicState((int) v[0], v[1], v[2], (int) v[3], (int) v[4], v[5] > 0.5);
    }

    // ------------------------------------------------------------------ session
    @Override
    public SessionLoadResult sessionLoad(String sessionJson) {
        JsonNode r = Json.parse(BybobyLabNative.sessionLoad(sessionJson));
        return new SessionLoadResult(r.path("ok").asBoolean(false), r.path("error").asText(""), r.path("warnings").asText(""), r.path("lengthSeconds").asDouble(0));
    }

    @Override public void sessionPlay() { BybobyLabNative.sessionPlay(); }

    @Override public void sessionStop() { BybobyLabNative.sessionStop(); }

    @Override public void sessionSeek(double seconds) { BybobyLabNative.sessionSeek(seconds); }

    @Override public void sessionSetLoop(boolean on, double startSeconds, double endSeconds) { BybobyLabNative.sessionSetLoop(on, startSeconds, endSeconds); }

    @Override
    public void sessionSetTrackMix(int track, float gain, float pan, boolean mute, boolean solo) {
        BybobyLabNative.sessionSetTrackMix(track, gain, pan, mute, solo);
    }

    @Override
    public SessionState sessionState() {
        double[] v = new double[6];
        if (!closed) BybobyLabNative.sessionState(v);
        return new SessionState(v[0] > 0.5, v[1], (int) v[2], v[3], v[4], v[5]);
    }

    // ------------------------------------------------------------------ recording
    @Override
    public RecordStartResult recordStart(RecordRequest q) {
        ObjectNode j = Json.object();
        j.put("diPath", q.diPath() == null ? "" : q.diPath().toAbsolutePath().toString());
        j.put("processedPath", q.processedPath() == null ? "" : q.processedPath().toAbsolutePath().toString());
        j.put("diStereo", q.diStereo());
        j.put("bitDepth", q.bitDepth());
        j.put("withTransport", q.withTransport());
        j.put("countInBeats", q.countInBeats());
        j.put("punchIn", q.punchIn());
        j.put("punchOut", q.punchOut());
        JsonNode r = Json.parse(BybobyLabNative.recordStart(j.toString()));
        return new RecordStartResult(r.path("ok").asBoolean(false), r.path("error").asText(""), r.path("diStereo").asBoolean(false), r.path("sampleRate").asInt(0));
    }

    @Override
    public RecordResult recordStop() {
        JsonNode r = Json.parse(BybobyLabNative.recordStop());
        List<Double> wraps = new ArrayList<>();
        for (JsonNode w : r.path("wraps")) wraps.add(w.asDouble());
        String di = r.path("diPath").asText(""), processed = r.path("processedPath").asText("");
        return new RecordResult(r.path("ok").asBoolean(false), r.path("error").asText(""), di.isEmpty() ? null : Path.of(di),
                processed.isEmpty() ? null : Path.of(processed), r.path("frames").asLong(0), r.path("sampleRate").asDouble(0),
                r.path("seconds").asDouble(0), r.path("startSeconds").asDouble(0), r.path("latencySeconds").asDouble(0),
                r.path("latencyReported").asBoolean(false), wraps, r.path("droppedFrames").asLong(0));
    }

    // ------------------------------------------------------------------ practice tools
    @Override
    public TunerReading tunerRead() {
        if (closed) return TunerReading.NONE;
        double[] v = new double[3];
        BybobyLabNative.tunerRead(v);
        return new TunerReading(v[0], v[1], v[2]);
    }

    @Override public void setTunerMute(boolean on) { BybobyLabNative.setTunerMute(on); }

    @Override public void drumsSet(boolean on, int pattern, float volumeDb, boolean fills) { BybobyLabNative.drumsSet(on, pattern, volumeDb, fills); }

    @Override
    public DrumState drumsState() {
        if (closed) return DrumState.STOPPED;
        double[] v = new double[6];
        BybobyLabNative.drumsState(v);
        return new DrumState(v[0] > 0.5, (int) v[1], (int) v[2], (int) v[3], (int) v[4], (int) v[5]);
    }

    @Override public String looperEnable() { return BybobyLabNative.looperEnable(); }

    @Override public void looperCommand(int command) { BybobyLabNative.looperCommand(command); }

    @Override public void looperSetLevelDb(float db) { BybobyLabNative.looperSetLevelDb(db); }

    @Override public void looperSetSync(boolean on) { BybobyLabNative.looperSetSync(on); }

    @Override
    public LooperState looperState() {
        if (closed) return LooperState.UNAVAILABLE;
        double[] v = new double[8];
        BybobyLabNative.looperState(v);
        return new LooperState((int) v[0], v[1], v[2], (int) v[3], (int) v[4], v[5], v[6], v[7] > 0.5);
    }

    @Override public void startLatencyTest() { BybobyLabNative.startLatencyTest(); }

    @Override public double latencyTestResultMs() { return BybobyLabNative.latencyTestResult(); }

    // ------------------------------------------------------------------ offline
    private static OfflineResult offline(String json, Path out) {
        JsonNode r = Json.parse(json);
        return new OfflineResult(r.path("ok").asBoolean(false), r.path("error").asText(""), out, r.path("seconds").asDouble(0),
                r.path("sampleRate").asDouble(0), r.path("warnings").asText(""));
    }

    @Override
    public OfflineResult renderSession(String sessionJson, Path out, int sampleRate, int bitDepth, double startSeconds, double endSeconds) {
        return offline(BybobyLabNative.renderSession(sessionJson, out.toAbsolutePath().toString(), sampleRate, bitDepth, startSeconds, endSeconds), out);
    }

    @Override
    public OfflineResult reamp(Path input, String rigJson, Path out, int bitDepth) {
        return offline(BybobyLabNative.reamp(input.toAbsolutePath().toString(), rigJson, out.toAbsolutePath().toString(), bitDepth), out);
    }

    @Override
    public OfflineResult exportMp3(Path input, Path mp3, int kbps) {
        return offline(BybobyLabNative.exportMp3(input.toAbsolutePath().toString(), mp3.toAbsolutePath().toString(), kbps), mp3);
    }

    @Override
    public float[] computePeaks(Path file, int buckets) {
        float[] peaks = BybobyLabNative.computePeaks(file.toAbsolutePath().toString(), buckets);
        return peaks == null ? new float[0] : peaks;
    }

    @Override
    public FileProbe probe(Path file) {
        JsonNode r = Json.parse(BybobyLabNative.probe(file.toAbsolutePath().toString()));
        return new FileProbe(r.path("ok").asBoolean(false), r.path("error").asText(""), r.path("sampleRate").asDouble(0), r.path("channels").asInt(0),
                r.path("frames").asLong(0), r.path("seconds").asDouble(0));
    }

    @Override public float offlineProgress() { return BybobyLabNative.offlineProgress(); }

    @Override public void cancelOffline() { BybobyLabNative.cancelOffline(); }

    // ------------------------------------------------------------------ VST3 plugins
    @Override public boolean pluginHostingAvailable() { return !closed && BybobyLabNative.pluginHostingCompiled(); }

    @Override
    public AudioTypes.PluginScan pluginScan(List<String> extraPaths) {
        com.fasterxml.jackson.databind.node.ArrayNode paths = Json.MAPPER.createArrayNode();
        if (extraPaths != null) extraPaths.forEach(paths::add);
        JsonNode r = Json.parse(BybobyLabNative.pluginScan(paths.toString()));
        List<AudioTypes.PluginInfo> plugins = new ArrayList<>();
        for (JsonNode p : r.path("plugins")) plugins.add(Json.convert(p, AudioTypes.PluginInfo.class));
        List<AudioTypes.PluginFailure> failed = new ArrayList<>();
        for (JsonNode f : r.path("failed")) failed.add(new AudioTypes.PluginFailure(f.path("path").asText(""), f.path("error").asText("")));
        return new AudioTypes.PluginScan(plugins, failed, r.path("error").asText(""));
    }

    @Override
    public AudioTypes.PluginLoadResult pluginLoad(String id, String path, String classId, String stateBase64) {
        JsonNode r = Json.parse(BybobyLabNative.pluginLoad(id, path, classId == null ? "" : classId, stateBase64 == null ? "" : stateBase64));
        if (!r.path("ok").asBoolean(false)) return AudioTypes.PluginLoadResult.failed(r.path("error").asText("The plugin could not be loaded"));
        return new AudioTypes.PluginLoadResult(true, "", r.path("name").asText(""), r.path("vendor").asText(""), r.path("classId").asText(""),
                r.path("latency").asInt(0), r.path("hasEditor").asBoolean(false), r.path("warning").asText(""));
    }

    @Override public void pluginUnload(String id) { if (!closed) BybobyLabNative.pluginUnload(id); }

    @Override public String pluginGetState(String id) { return closed ? "" : BybobyLabNative.pluginGetState(id); }

    @Override public String pluginSetState(String id, String stateBase64) { return BybobyLabNative.pluginSetState(id, stateBase64 == null ? "" : stateBase64); }

    @Override public String pluginShowEditor(String id) { return BybobyLabNative.pluginShowEditor(id); }

    @Override public void pluginHideEditor(String id) { if (!closed) BybobyLabNative.pluginHideEditor(id); }

    @Override
    public List<AudioTypes.PluginInstanceStatus> pluginStatus() {
        if (closed) return List.of();
        List<AudioTypes.PluginInstanceStatus> list = new ArrayList<>();
        for (JsonNode i : Json.parse(BybobyLabNative.pluginStatus()).path("instances")) list.add(Json.convert(i, AudioTypes.PluginInstanceStatus.class));
        return list;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        BybobyLabNative.shutdown();
    }
}
