package com.bybobylab.audio;

import java.nio.file.Path;
import java.util.List;

/** Data carriers exchanged with the audio engine. All immutable. */
public final class AudioTypes {
    private AudioTypes() {}

    /** One device (WASAPI / DirectSound endpoint, or an ASIO driver which is input and output at once). */
    public record DeviceInfo(String backend, String id, String name, boolean isInput, boolean isOutput, boolean isDefaultInput,
                             boolean isDefaultOutput, boolean available, String status, int inputChannels, int outputChannels,
                             List<String> inputChannelNames, List<String> outputChannelNames, List<Integer> sampleRates,
                             int defaultSampleRate, int minBuffer, int maxBuffer, int preferredBuffer, List<Integer> bufferSizes) {
        public DeviceInfo {
            inputChannelNames = inputChannelNames == null ? List.of() : List.copyOf(inputChannelNames);
            outputChannelNames = outputChannelNames == null ? List.of() : List.copyOf(outputChannelNames);
            sampleRates = sampleRates == null ? List.of() : List.copyOf(sampleRates);
            bufferSizes = bufferSizes == null ? List.of() : List.copyOf(bufferSizes);
            status = status == null ? "" : status;
        }
    }

    /** A driver model ("asio", "wasapi", "dsound") and the devices it exposes. */
    public record BackendInfo(String id, String name, boolean available, String error, List<DeviceInfo> devices) {
        public BackendInfo {
            devices = devices == null ? List.of() : List.copyOf(devices);
            error = error == null ? "" : error;
        }
    }

    /**
     * What to open. {@code inputId} empty = no input (playback only); {@code outputId} empty = system default
     * output. For ASIO both ids are the driver id. {@code sampleRate}/{@code bufferFrames} 0 = driver default.
     * {@code sharedOutput} (WASAPI with {@code exclusive}): only the input is taken exclusively, the output stays
     * shared, so other applications (a browser, a tab player) can still be heard on it.
     */
    public record DeviceConfig(String backend, String inputId, String outputId, boolean exclusive, int sampleRate, int bufferFrames,
                               boolean sharedOutput) {
        public DeviceConfig(String backend, String inputId, String outputId, boolean exclusive, int sampleRate, int bufferFrames) {
            this(backend, inputId, outputId, exclusive, sampleRate, bufferFrames, false);
        }

        public static DeviceConfig defaultOutput() { return new DeviceConfig("wasapi", "", "", false, 0, 0); }

        public boolean hasInput() { return inputId != null && !inputId.isEmpty(); }
    }

    public record OpenResult(boolean ok, String error) {}

    /** Snapshot of the device stream. {@code state} is "stopped", "running" or "lost". */
    public record AudioStatus(String state, String backend, boolean exclusive, String inputId, String outputId, String inputName,
                              String outputName, double sampleRate, int bufferFrames, double bufferMs, int inputChannels,
                              int outputChannels, List<String> inputChannelNames, List<String> outputChannelNames,
                              double inputLatencyMs, double outputLatencyMs, boolean latencyReported, String note, String lostReason,
                              double cpuLoad, int dropouts, long callbackCount, boolean asioCompiled, boolean sharedOutput) {
        public AudioStatus {
            state = state == null ? "stopped" : state;
            inputChannelNames = inputChannelNames == null ? List.of() : List.copyOf(inputChannelNames);
            outputChannelNames = outputChannelNames == null ? List.of() : List.copyOf(outputChannelNames);
            inputName = inputName == null ? "" : inputName;
            outputName = outputName == null ? "" : outputName;
            note = note == null ? "" : note;
            lostReason = lostReason == null ? "" : lostReason;
            backend = backend == null ? "" : backend;
        }

        public static AudioStatus stopped() {
            return new AudioStatus("stopped", "", false, "", "", "", "", 0, 0, 0, 0, 0, List.of(), List.of(), -1, -1, false, "", "", 0, 0, 0, false, false);
        }

        public boolean running() { return "running".equals(state); }

        public boolean lost() { return "lost".equals(state); }

        public boolean hasInput() { return running() && inputChannels > 0; }
    }

    /** Music transport snapshot. */
    public record MusicState(int state, double position, double duration, int serial, int underruns, boolean hasQueuedNext) {
        public static final int STOPPED = 0, PLAYING = 1, PAUSED = 2, ENDED = 3;

        public boolean playing() { return state == PLAYING; }

        public boolean ended() { return state == ENDED; }
    }

    public record MusicOpenResult(boolean ok, String error, double seconds, int channels) {}

    /** Session transport snapshot. {@code recordState}: 0 idle, 1 count-in, 2 recording. */
    public record SessionState(boolean playing, double position, int recordState, double countInRemaining, double recordedSeconds,
                               double length) {
        public boolean recording() { return recordState == 2; }

        public boolean countingIn() { return recordState == 1; }
    }

    public record SessionLoadResult(boolean ok, String error, String warnings, double lengthSeconds) {}

    /**
     * A recording to start. Either path may be null. {@code punchIn}/{@code punchOut} in seconds, negative = off.
     * {@code withTransport} false records without moving the session transport (practice mode).
     */
    public record RecordRequest(Path diPath, Path processedPath, boolean diStereo, int bitDepth, boolean withTransport,
                                int countInBeats, double punchIn, double punchOut) {}

    public record RecordStartResult(boolean ok, String error, boolean diStereo, int sampleRate) {}

    /**
     * A finished recording. {@code startSeconds} is the session position of the first captured frame;
     * {@code latencySeconds} is the round trip to subtract when aligning the take (driver-reported when
     * {@code latencyReported}, otherwise estimated from the buffer size); {@code wraps} are offsets into the
     * recording at which a loop pass ended (each pass is one take).
     */
    public record RecordResult(boolean ok, String error, Path diPath, Path processedPath, long frames, double sampleRate, double seconds,
                               double startSeconds, double latencySeconds, boolean latencyReported, List<Double> wraps, long droppedFrames) {
        public RecordResult {
            wraps = wraps == null ? List.of() : List.copyOf(wraps);
        }
    }

    public record OfflineResult(boolean ok, String error, Path path, double seconds, double sampleRate, String warnings) {}

    public record FileProbe(boolean ok, String error, double sampleRate, int channels, long frames, double seconds) {}

    /** What the tuner hears: {@code hz} 0 = no clear pitch; {@code clarity} 0..1; {@code levelDb} of the input. */
    public record TunerReading(double hz, double clarity, double levelDb) {
        public static final TunerReading NONE = new TunerReading(0, 0, -120);

        public boolean hasPitch() { return hz > 0; }
    }

    /** Practice drums: {@code pattern} indexes {@link EngineDescription#drums()}; {@code bar} counts from 0 since the start. */
    public record DrumState(boolean running, int pattern, int bar, int beat, int beatsPerBar, int stepsPerBeat) {
        public static final DrumState STOPPED = new DrumState(false, 0, 0, 0, 4, 2);
    }

    /**
     * Looper snapshot. {@code state} is one of the constants ({@link #NO_MEMORY} before {@code looperEnable});
     * positions and lengths in seconds; {@code undo} 0 none, 1 undo possible, 2 redo possible; {@code waiting}
     * 1 for the next bar to record, 2 for the bar end to close the loop, 3 for the next bar to play.
     */
    /**
     * A VST3 effect installed on this PC: the module file, the effect class inside it and what the plugin says
     * about itself. {@code subCategories} is VST3's "|"-separated list, e.g. "Fx|Guitar".
     */
    public record PluginInfo(String path, String name, String vendor, String version, String classId, String subCategories) {
        public PluginInfo {
            path = path == null ? "" : path;
            name = name == null ? "" : name;
            vendor = vendor == null ? "" : vendor;
            version = version == null ? "" : version;
            classId = classId == null ? "" : classId;
            subCategories = subCategories == null ? "" : subCategories;
        }
    }

    /** A plugin file that could not be read during a scan. */
    public record PluginFailure(String path, String error) {}

    /** Result of a plugin scan; {@code error} is set when hosting is unavailable altogether. */
    public record PluginScan(List<PluginInfo> plugins, List<PluginFailure> failed, String error) {
        public PluginScan {
            plugins = plugins == null ? List.of() : List.copyOf(plugins);
            failed = failed == null ? List.of() : List.copyOf(failed);
            error = error == null ? "" : error;
        }
    }

    /**
     * Result of loading a plugin instance. {@code warning} is set when the plugin started but did not accept
     * the stored settings; {@code latency} is in samples.
     */
    public record PluginLoadResult(boolean ok, String error, String name, String vendor, String classId, int latency, boolean hasEditor,
                                   String warning) {
        public PluginLoadResult {
            error = error == null ? "" : error;
            name = name == null ? "" : name;
            vendor = vendor == null ? "" : vendor;
            classId = classId == null ? "" : classId;
            warning = warning == null ? "" : warning;
        }

        public static PluginLoadResult failed(String error) { return new PluginLoadResult(false, error, "", "", "", 0, false, ""); }
    }

    /**
     * A loaded plugin instance. {@code changes} counts edits made inside the plugin (its window, its own
     * presets) and only ever grows; {@code active} is false while it is not processing.
     */
    public record PluginInstanceStatus(String id, String name, String vendor, String path, String classId, int latency, boolean editorOpen,
                                       long changes, boolean active) {}

    public record LooperState(int state, double position, double length, int undo, int waiting, double recorded, double capacity, boolean busy) {
        public static final int NO_MEMORY = -1, EMPTY = 0, RECORDING = 1, PLAYING = 2, OVERDUBBING = 3, STOPPED = 4;
        public static final int CMD_PRESS = 1, CMD_STOP = 2, CMD_CLEAR = 3, CMD_UNDO = 4;
        public static final int WAIT_RECORD = 1, WAIT_CLOSE = 2, WAIT_PLAY = 3;
        public static final LooperState UNAVAILABLE = new LooperState(NO_MEMORY, 0, 0, 0, 0, 0, 0, false);

        public boolean hasLoop() { return length > 0 && (state == PLAYING || state == OVERDUBBING || state == STOPPED); }

        public boolean canUndo() { return undo == 1; }

        public boolean canRedo() { return undo == 2; }
    }

}
