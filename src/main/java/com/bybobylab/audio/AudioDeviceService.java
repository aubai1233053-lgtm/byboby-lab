package com.bybobylab.audio;

import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.BackendInfo;
import com.bybobylab.audio.AudioTypes.DeviceConfig;
import com.bybobylab.audio.AudioTypes.DeviceInfo;
import com.bybobylab.audio.AudioTypes.OpenResult;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the audio device: which one is wanted, opening it, watching it, bringing it back.
 *
 * <p>Policy:
 * <ul>
 *   <li>The device the user applied is the only one opened on their behalf. If it cannot be opened,
 *       nothing is substituted: the failure is published and the service keeps looking for the device.</li>
 *   <li>On the very first start (nothing configured) the system default output is opened for playback
 *       only, so the music player works, and {@link SetupNeeded} is published.</li>
 *   <li>If the stream is lost (interface unplugged, driver reset) the service re-opens the same device
 *       as soon as it is available again.</li>
 * </ul>
 */
public final class AudioDeviceService implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(AudioDeviceService.class.getName());

    /** Published (from a worker thread) whenever the polled status changes. */
    public record StatusChanged(AudioStatus status, String lastError) {}

    /** Published after a device list refresh. */
    public record DevicesChanged(List<BackendInfo> backends) {}

    /** Published after every successful open: modules re-send their rig, session, EQ and levels. */
    public record EngineStarted(AudioStatus status) {}

    /** Published when no interface has been configured yet. */
    public record SetupNeeded() {}

    private final AudioEngine engine;
    private final SettingsService settings;
    private final EventBus events;
    private final AppExecutors executors;

    private volatile AudioStatus status = AudioStatus.stopped();
    private volatile List<BackendInfo> devices = List.of();
    private volatile DeviceConfig wanted;
    private volatile String lastError = "";
    private volatile boolean fallbackActive;
    private volatile long lastReconnectAttempt;
    private volatile boolean opening;
    private ScheduledFuture<?> poller;
    private String lastPublishedKey = "";

    public AudioDeviceService(AudioEngine engine, SettingsService settings, EventBus events, AppExecutors executors) {
        this.engine = engine;
        this.settings = settings;
        this.events = events;
        this.executors = executors;
        this.wanted = savedConfig().orElse(null);
    }

    // ------------------------------------------------------------------ lifecycle
    /** Starts status polling. */
    public void start() {
        poller = executors.scheduler().scheduleWithFixedDelay(this::poll, 300, 500, TimeUnit.MILLISECONDS);
    }

    /** Opens the saved device, or on first run the default output for playback only. */
    public CompletableFuture<OpenResult> restoreOnStartup() {
        if (!engine.isAvailable()) {
            lastError = engine.unavailableReason();
            return CompletableFuture.completedFuture(new OpenResult(false, lastError));
        }
        DeviceConfig saved = wanted;
        if (saved == null) {
            events.publish(new SetupNeeded());
            return openInternal(DeviceConfig.defaultOutput(), false, true);
        }
        return openInternal(saved, false, false);
    }

    @Override
    public void close() {
        if (poller != null) poller.cancel(false);
        try {
            engine.closeDevice();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Closing the audio device failed", e);
        }
    }

    // ------------------------------------------------------------------ queries
    public AudioStatus status() { return status; }

    public String lastError() { return lastError; }

    public List<BackendInfo> devices() { return devices; }

    /** The device the user chose (may currently be unavailable), if any. */
    public Optional<DeviceConfig> wantedConfig() { return Optional.ofNullable(wanted); }

    /** True while the default output is standing in for music playback because the chosen device is unavailable. */
    public boolean fallbackActive() { return fallbackActive; }

    public boolean isConfigured() { return settings.getBoolean(SettingKeys.AUDIO_CONFIGURED, false); }

    public String wantedInputName() { return settings.getString(SettingKeys.AUDIO_INPUT_NAME, ""); }

    public String wantedOutputName() { return settings.getString(SettingKeys.AUDIO_OUTPUT_NAME, ""); }

    /** First enumerated device whose driver-reported name mentions Swissonic, if one is connected. */
    public static Optional<DeviceInfo> findSwissonic(List<BackendInfo> backends, String backendId, boolean input) {
        return backends.stream().filter(b -> b.id().equals(backendId)).flatMap(b -> b.devices().stream())
                .filter(d -> d.available() && (input ? d.isInput() : d.isOutput()) && d.name().toLowerCase().contains("swissonic")).findFirst();
    }

    public static boolean anySwissonic(List<BackendInfo> backends) {
        return backends.stream().flatMap(b -> b.devices().stream()).anyMatch(d -> d.name().toLowerCase().contains("swissonic"));
    }

    // ------------------------------------------------------------------ device operations
    /** Re-enumerates devices on the audio-control thread. */
    public CompletableFuture<List<BackendInfo>> refreshDevices() {
        return executors.onAudioControl(() -> {
            List<BackendInfo> list = engine.listDevices();
            devices = list;
            events.publish(new DevicesChanged(list));
            return list;
        });
    }

    /** Opens the device the user selected and remembers it as the wanted device. */
    public CompletableFuture<OpenResult> apply(DeviceConfig config) { return openInternal(config, true, false); }

    /** Tries the wanted device again (after "Retry" or when it reappears). */
    public CompletableFuture<OpenResult> retry() {
        DeviceConfig cfg = wanted;
        return cfg == null ? openInternal(DeviceConfig.defaultOutput(), false, true) : openInternal(cfg, false, false);
    }

    /**
     * Explicit user decision: use the system default output for music while the chosen interface is
     * unavailable. Guitar input stays unavailable; the wanted device is still restored when it returns.
     */
    public CompletableFuture<OpenResult> useDefaultOutputForNow() { return openInternal(DeviceConfig.defaultOutput(), false, true); }

    public CompletableFuture<Void> stop() {
        return executors.onAudioControl(() -> {
            engine.closeDevice();
            fallbackActive = false;
            poll();
        });
    }

    private CompletableFuture<OpenResult> openInternal(DeviceConfig config, boolean remember, boolean fallback) {
        opening = true;
        return executors.onAudioControl(() -> {
            try {
                OpenResult r = engine.openDevice(config);
                if (r.ok()) {
                    lastError = "";
                    fallbackActive = fallback;
                    applyRouting();
                    AudioStatus now = engine.status();
                    status = now;
                    if (remember) {
                        wanted = config;
                        save(config, now);
                    }
                    events.publish(new EngineStarted(now));
                } else {
                    lastError = r.error();
                    if (remember) {  // the user asked for this device: remember the choice even though it failed
                        wanted = config;
                        save(config, null);
                    }
                    LOG.warning("Audio device could not be opened: " + r.error());
                }
                lastPublishedKey = "";
                poll();
                return r;
            } finally {
                opening = false;
            }
        });
    }

    // ------------------------------------------------------------------ routing and levels (persisted)
    public int inputChannel() { return settings.getInt(SettingKeys.AUDIO_INPUT_CHANNEL, 0); }

    public void setInputChannel(int channel) {
        settings.put(SettingKeys.AUDIO_INPUT_CHANNEL, channel);
        engine.setInputChannel(channel);
    }

    public int outputLeft() { return settings.getInt(SettingKeys.AUDIO_OUT_LEFT, 0); }

    public int outputRight() { return settings.getInt(SettingKeys.AUDIO_OUT_RIGHT, 1); }

    public void setOutputChannels(int left, int right) {
        settings.put(SettingKeys.AUDIO_OUT_LEFT, left);
        settings.put(SettingKeys.AUDIO_OUT_RIGHT, right);
        engine.setOutputChannels(left, right);
    }

    public double inputGainDb() { return settings.getDouble(SettingKeys.AUDIO_INPUT_GAIN_DB, 0.0); }

    public void setInputGainDb(double db) {
        settings.put(SettingKeys.AUDIO_INPUT_GAIN_DB, db);
        engine.setInputGainDb((float) db);
    }

    public double outputGainDb() { return settings.getDouble(SettingKeys.AUDIO_OUTPUT_GAIN_DB, -6.0); }

    public void setOutputGainDb(double db) {
        settings.put(SettingKeys.AUDIO_OUTPUT_GAIN_DB, db);
        engine.setOutputGainDb((float) db);
    }

    public double guitarVolumeDb() { return settings.getDouble(SettingKeys.AUDIO_GUITAR_VOLUME_DB, 0.0); }

    public void setGuitarVolumeDb(double db) {
        settings.put(SettingKeys.AUDIO_GUITAR_VOLUME_DB, db);
        engine.setGuitarVolumeDb((float) db);
    }

    public boolean monitoring() { return settings.getBoolean(SettingKeys.AUDIO_MONITORING, true); }

    public void setMonitoring(boolean on) {
        settings.put(SettingKeys.AUDIO_MONITORING, on);
        engine.setMonitoring(on);
    }

    private void applyRouting() {
        engine.setInputChannel(inputChannel());
        engine.setOutputChannels(outputLeft(), outputRight());
        engine.setInputGainDb((float) inputGainDb());
        engine.setOutputGainDb((float) outputGainDb());
        engine.setGuitarVolumeDb((float) guitarVolumeDb());
        engine.setMonitoring(monitoring());
    }

    // ------------------------------------------------------------------ buffer presets
    /**
     * The three practical buffer presets for a backend, in frames. For ASIO the values are snapped to the
     * sizes the driver actually offers. Smaller buffers mean lower latency and a higher risk of drop-outs.
     */
    public static Map<String, Integer> bufferPresets(String backend, boolean exclusive, int sampleRate, DeviceInfo device) {
        double scale = sampleRate > 0 ? sampleRate / 48000.0 : 1.0;
        int low, balanced, stable;
        if ("asio".equals(backend)) {
            low = 64;
            balanced = 256;
            stable = 1024;
        } else if ("wasapi".equals(backend) && exclusive) {
            low = 128;
            balanced = 256;
            stable = 512;
        } else if ("wasapi".equals(backend)) {
            low = 144;       // only honoured by drivers that support low-latency shared streams
            balanced = 480;  // the standard 10 ms Windows period
            stable = 960;
        } else {
            low = 960;
            balanced = 1440;
            stable = 2880;
        }
        Map<String, Integer> presets = new LinkedHashMap<>();
        presets.put("Low Latency", snap((int) Math.round(low * scale), device));
        presets.put("Balanced", snap((int) Math.round(balanced * scale), device));
        presets.put("Stable", snap((int) Math.round(stable * scale), device));
        return presets;
    }

    private static int snap(int frames, DeviceInfo device) {
        if (device == null || device.bufferSizes().isEmpty()) return frames;
        int best = device.bufferSizes().get(0);
        for (int s : device.bufferSizes()) if (Math.abs(s - frames) < Math.abs(best - frames)) best = s;
        return best;
    }

    // ------------------------------------------------------------------ persistence
    private Optional<DeviceConfig> savedConfig() {
        if (!settings.getBoolean(SettingKeys.AUDIO_CONFIGURED, false)) return Optional.empty();
        return Optional.of(new DeviceConfig(settings.getString(SettingKeys.AUDIO_BACKEND, "wasapi"), settings.getString(SettingKeys.AUDIO_INPUT_ID, ""),
                settings.getString(SettingKeys.AUDIO_OUTPUT_ID, ""), settings.getBoolean(SettingKeys.AUDIO_EXCLUSIVE, false),
                settings.getInt(SettingKeys.AUDIO_SAMPLE_RATE, 0), settings.getInt(SettingKeys.AUDIO_BUFFER_FRAMES, 0),
                settings.getBoolean(SettingKeys.AUDIO_SHARED_OUTPUT, false)));
    }

    private void save(DeviceConfig c, AudioStatus opened) {
        settings.put(SettingKeys.AUDIO_CONFIGURED, true);
        settings.put(SettingKeys.AUDIO_BACKEND, c.backend());
        settings.put(SettingKeys.AUDIO_INPUT_ID, c.inputId() == null ? "" : c.inputId());
        settings.put(SettingKeys.AUDIO_OUTPUT_ID, c.outputId() == null ? "" : c.outputId());
        settings.put(SettingKeys.AUDIO_EXCLUSIVE, c.exclusive());
        settings.put(SettingKeys.AUDIO_SHARED_OUTPUT, c.sharedOutput());
        settings.put(SettingKeys.AUDIO_SAMPLE_RATE, c.sampleRate());
        settings.put(SettingKeys.AUDIO_BUFFER_FRAMES, c.bufferFrames());
        if (opened != null) {
            settings.put(SettingKeys.AUDIO_INPUT_NAME, opened.inputName());
            settings.put(SettingKeys.AUDIO_OUTPUT_NAME, opened.outputName());
        } else {
            settings.put(SettingKeys.AUDIO_INPUT_NAME, nameOf(c.backend(), c.inputId()));
            settings.put(SettingKeys.AUDIO_OUTPUT_NAME, nameOf(c.backend(), c.outputId()));
        }
    }

    private String nameOf(String backend, String id) {
        if (id == null || id.isEmpty()) return "";
        return devices.stream().filter(b -> b.id().equals(backend)).flatMap(b -> b.devices().stream()).filter(d -> d.id().equals(id))
                .map(DeviceInfo::name).findFirst().orElse("");
    }

    // ------------------------------------------------------------------ monitoring
    private void poll() {
        try {
            AudioStatus now = engine.isAvailable() ? engine.status() : AudioStatus.stopped();
            status = now;
            String key = now.state() + '|' + now.inputName() + '|' + now.outputName() + '|' + now.sampleRate() + '|' + now.bufferFrames() + '|'
                    + now.dropouts() + '|' + Math.round(now.cpuLoad() * 100) + '|' + lastError + '|' + fallbackActive;
            if (!key.equals(lastPublishedKey)) {
                lastPublishedKey = key;
                events.publish(new StatusChanged(now, lastError));
            }
            maybeReconnect(now);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Audio status poll failed", e);
        }
    }

    /** Re-opens the wanted device when it is not the one running (lost stream, failed open, fallback in use). */
    private void maybeReconnect(AudioStatus now) {
        DeviceConfig cfg = wanted;
        if (cfg == null || opening || !engine.isAvailable()) return;
        if (!settings.getBoolean(SettingKeys.AUDIO_AUTO_RECONNECT, true)) return;
        boolean wantedRunning = now.running() && !fallbackActive;
        if (wantedRunning) return;
        long t = System.currentTimeMillis();
        if (t - lastReconnectAttempt < 3000) return;
        lastReconnectAttempt = t;
        opening = true;
        executors.onAudioControl(() -> {
            try {
                List<BackendInfo> list = engine.listDevices();
                devices = list;
                events.publish(new DevicesChanged(list));
                if (isPresent(list, cfg)) {
                    LOG.info("The configured audio device is available again - reconnecting");
                    OpenResult r = engine.openDevice(cfg);
                    if (r.ok()) {
                        lastError = "";
                        fallbackActive = false;
                        applyRouting();
                        status = engine.status();
                        events.publish(new EngineStarted(status));
                    } else {
                        lastError = r.error();
                        if (fallbackActive) engine.openDevice(DeviceConfig.defaultOutput());  // keep the music going as the user asked
                    }
                    lastPublishedKey = "";
                }
            } finally {
                opening = false;
            }
            return null;
        });
    }

    private static boolean isPresent(List<BackendInfo> list, DeviceConfig cfg) {
        for (BackendInfo b : list) {
            if (!b.id().equals(cfg.backend())) continue;
            boolean in = !cfg.hasInput(), out = cfg.outputId() == null || cfg.outputId().isEmpty();
            for (DeviceInfo d : b.devices()) {
                if (!d.available()) continue;
                if (d.id().equals(cfg.inputId())) in = true;
                if (d.id().equals(cfg.outputId())) out = true;
            }
            return in && out;
        }
        return false;
    }
}
