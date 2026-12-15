package com.bybobylab.settings;

/** Every persisted setting key, grouped as in the Settings workspace. Defaults live next to the reads. */
public final class SettingKeys {
    private SettingKeys() {}

    // ---- General ----
    public static final String THEME = "general.theme";                         // "dark" | "graphite"
    public static final String STARTUP_WORKSPACE = "general.startupWorkspace";  // workspace id or "last"
    public static final String LAST_WORKSPACE = "general.lastWorkspace";
    public static final String MUSIC_FOLDER = "general.musicFolder";
    public static final String PROJECTS_FOLDER = "general.projectsFolder";
    public static final String RESTORE_SESSION = "general.restoreSession";      // reopen last project / queue on start

    // ---- Audio ----
    public static final String AUDIO_CONFIGURED = "audio.configured";           // false until the user has applied a device
    public static final String AUDIO_BACKEND = "audio.backend";                 // "asio" | "wasapi" | "dsound"
    public static final String AUDIO_EXCLUSIVE = "audio.exclusive";
    public static final String AUDIO_SHARED_OUTPUT = "audio.sharedOutput";        // with exclusive: input exclusive, output shared
    public static final String AUDIO_INPUT_ID = "audio.inputId";
    public static final String AUDIO_OUTPUT_ID = "audio.outputId";
    public static final String AUDIO_INPUT_NAME = "audio.inputName";            // shown when the device is missing
    public static final String AUDIO_OUTPUT_NAME = "audio.outputName";
    public static final String AUDIO_SAMPLE_RATE = "audio.sampleRate";          // 0 = device default
    public static final String AUDIO_BUFFER_FRAMES = "audio.bufferFrames";      // 0 = driver default
    public static final String AUDIO_INPUT_CHANNEL = "audio.inputChannel";
    public static final String AUDIO_OUT_LEFT = "audio.outputLeft";
    public static final String AUDIO_OUT_RIGHT = "audio.outputRight";
    public static final String AUDIO_INPUT_GAIN_DB = "audio.inputGainDb";
    public static final String AUDIO_OUTPUT_GAIN_DB = "audio.outputGainDb";     // master volume
    public static final String AUDIO_MONITORING = "audio.monitoring";
    public static final String AUDIO_GUITAR_VOLUME_DB = "audio.guitarVolumeDb";
    public static final String AUDIO_AUTO_RECONNECT = "audio.autoReconnect";
    public static final String AUDIO_MEASURED_LATENCY_MS = "audio.measuredLatencyMs";  // loopback result, -1 if never measured

    // ---- Playback ----
    public static final String PLAYBACK_VOLUME = "playback.volume";             // 0..1 fader position
    public static final String PLAYBACK_SHUFFLE = "playback.shuffle";
    public static final String PLAYBACK_REPEAT = "playback.repeat";             // "off" | "all" | "one"
    public static final String PLAYBACK_GAPLESS = "playback.gapless";
    public static final String PLAYBACK_RESUME = "playback.resumeOnStart";
    public static final String PLAYBACK_EQ_ENABLED = "playback.eq.enabled";
    public static final String PLAYBACK_EQ_PRESET = "playback.eq.preset";
    public static final String PLAYBACK_EQ_GAINS = "playback.eq.gains";         // 10 comma-separated dB values
    public static final String PLAYBACK_EQ_PREAMP = "playback.eq.preampDb";

    // ---- Recording ----
    public static final String RECORDING_FORMAT = "recording.format";           // "wav"
    public static final String RECORDING_BIT_DEPTH = "recording.bitDepth";      // 16 | 24 | 32
    public static final String RECORDING_FOLDER = "recording.folder";           // empty = inside the project
    public static final String RECORDING_COUNT_IN_BARS = "recording.countInBars";
    public static final String RECORDING_METRONOME = "recording.metronome";
    public static final String RECORDING_METRONOME_DB = "recording.metronomeDb";
    public static final String RECORDING_TEMPO = "recording.tempo";
    public static final String RECORDING_BEATS_PER_BAR = "recording.beatsPerBar";
    public static final String RECORDING_RECORD_DI = "recording.recordDi";      // also keep the dry signal
    public static final String RECORDING_LATENCY_OFFSET_MS = "recording.latencyOffsetMs";  // manual addition to the compensation
    public static final String EXPORT_MP3_KBPS = "export.mp3Kbps";
    public static final String PRACTICE_FOLDER = "practice.folder";

    // ---- Interface ----
    public static final String UI_SCALE = "ui.scale";                           // 0.8 .. 1.5
    public static final String UI_VISUALIZER = "ui.visualizer";                 // "bars" | "line" | "off"
    public static final String UI_SHOW_INSPECTOR = "ui.showInspector";
    public static final String UI_NAV_COLLAPSED = "ui.navCollapsed";
    public static final String UI_SHORTCUT_PREFIX = "ui.shortcut.";             // + action id -> key combination text
    public static final String UI_WINDOW_BOUNDS = "ui.windowBounds";            // x,y,w,h,maximised
}
