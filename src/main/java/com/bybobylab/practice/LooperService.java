package com.bybobylab.practice;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.LooperState;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.settings.SettingsService;
import java.util.concurrent.CompletableFuture;

/**
 * The practice looper. The engine records the guitar rig's output into a loop of up to a minute and plays
 * it back; one main button walks through record, play and overdub (like a looper pedal). This service
 * keeps the level and the sync setting and makes sure the loop memory exists before the first command.
 * Leaving the practice workspace stops playback but keeps the loop.
 */
public final class LooperService {
    static final String KEY_DB = "practice.looper.db", KEY_SYNC = "practice.looper.sync";
    public static final double MIN_DB = -30, MAX_DB = 6;

    private final AudioEngine engine;
    private final SettingsService settings;
    private final AppExecutors executors;
    private volatile boolean enabled, active;

    public LooperService(AudioEngine engine, SettingsService settings, AppExecutors executors) {
        this.engine = engine;
        this.settings = settings;
        this.executors = executors;
    }

    public double levelDb() { return Math.max(MIN_DB, Math.min(MAX_DB, settings.getDouble(KEY_DB, 0.0))); }

    public void setLevelDb(double db) {
        settings.put(KEY_DB, Math.max(MIN_DB, Math.min(MAX_DB, db)));
        engine.looperSetLevelDb((float) levelDb());
    }

    /** With the drums running: recording and playback start on a bar line, loops are whole bars. */
    public boolean sync() { return settings.getBoolean(KEY_SYNC, true); }

    public void setSync(boolean on) {
        settings.put(KEY_SYNC, on);
        engine.looperSetSync(on);
    }

    /** Allocates the loop memory (once). Completes with "" or an error message. */
    public CompletableFuture<String> enable() {
        // after a sample-rate change the engine re-allocates the loop; if that failed it has none again
        if (enabled && engine.looperState().state() != LooperState.NO_MEMORY) return CompletableFuture.completedFuture("");

        return executors.onAudioControl(() -> {
            String error = engine.looperEnable();
            if (error.isEmpty()) {
                enabled = true;
                applySettings();
            }
            return error;
        });
    }

    public boolean enabled() { return enabled; }

    /** The main button: record, close the loop and play, overdub, stop overdubbing, play again. */
    public CompletableFuture<String> press() { return enable().thenApply(error -> send(error, LooperState.CMD_PRESS)); }

    public void stop() { if (enabled) engine.looperCommand(LooperState.CMD_STOP); }

    public void clear() { if (enabled) engine.looperCommand(LooperState.CMD_CLEAR); }

    /** Takes back the last overdub, or puts it back when it was just taken back. */
    public void undo() { if (enabled) engine.looperCommand(LooperState.CMD_UNDO); }

    private String send(String error, int command) {
        if (error.isEmpty()) engine.looperCommand(command);
        return error;
    }

    public LooperState state() { return engine.looperState(); }

    public void activate() {
        active = true;
        applySettings();
    }

    public void deactivate() {
        active = false;
        stop();
    }

    public boolean isActive() { return active; }

    private void applySettings() {
        engine.looperSetLevelDb((float) levelDb());
        engine.looperSetSync(sync());
    }
}
