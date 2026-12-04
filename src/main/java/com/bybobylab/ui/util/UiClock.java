package com.bybobylab.ui.util;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.audio.Meters;
import com.bybobylab.core.EventBus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javafx.animation.AnimationTimer;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.Node;

/**
 * The single display-rate clock of the user interface (about 30 frames per second).
 *
 * <p>Once per frame it takes one snapshot of the engine - meters, music transport, session transport -
 * and then runs the subscribed callbacks, so every meter, playhead and position label reads the same
 * consistent values and the engine is polled exactly once regardless of how many widgets are showing.
 * Registered in the application context; obtain it with {@code context.get(UiClock.class)}.
 */
public final class UiClock {
    private final AudioEngine engine;
    private final float[] meters = new float[Meters.COUNT];
    private final float[][] spectrum = new float[2][];
    private final boolean[] spectrumFresh = new boolean[2];
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final ReadOnlyObjectWrapper<AudioStatus> status = new ReadOnlyObjectWrapper<>(AudioStatus.stopped());
    private final ReadOnlyObjectWrapper<String> lastError = new ReadOnlyObjectWrapper<>("");
    private MusicState music = new MusicState(MusicState.STOPPED, 0, 0, 0, 0, false);
    private SessionState session = new SessionState(false, 0, 0, 0, 0, 0);
    private long lastFrame;
    private long frameCount;
    private final AnimationTimer timer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            if (now - lastFrame < 30_000_000L) return;  // ~33 fps
            lastFrame = now;
            tick();
        }
    };

    public UiClock(AudioEngine engine, AudioDeviceService devices, EventBus events) {
        this.engine = engine;
        status.set(devices.status());
        lastError.set(devices.lastError());
        events.subscribe(AudioDeviceService.StatusChanged.class, Fx.onFx(e -> {
            status.set(e.status());
            lastError.set(e.lastError());
        }));
    }

    public void start() { timer.start(); }

    public void stop() { timer.stop(); }

    /** Advances one frame immediately (used by tests and screenshots). */
    public void tick() {
        frameCount++;
        engine.readMeters(meters);
        music = engine.musicState();
        session = engine.sessionState();
        spectrumFresh[0] = spectrumFresh[1] = false;
        for (Runnable r : listeners) r.run();
    }

    /** Runs {@code callback} every frame until the returned handle is run. */
    public Runnable onFrame(Runnable callback) {
        listeners.add(callback);
        return () -> listeners.remove(callback);
    }

    /**
     * Runs {@code callback} every frame, but only while {@code node} is part of a showing window.
     * Use this for meters and playheads so that hidden workspaces cost nothing.
     */
    public void whileShowing(Node node, Runnable callback) {
        Runnable guarded = () -> {
            if (node.getScene() != null && node.getScene().getWindow() != null && node.getScene().getWindow().isShowing() && isTreeVisible(node)) callback.run();
        };
        final Runnable[] handle = new Runnable[1];
        node.sceneProperty().addListener((obs, old, scene) -> {
            if (scene != null && handle[0] == null) handle[0] = onFrame(guarded);
            else if (scene == null && handle[0] != null) {
                handle[0].run();
                handle[0] = null;
            }
        });
        if (node.getScene() != null) handle[0] = onFrame(guarded);
    }

    private static boolean isTreeVisible(Node node) {
        for (Node n = node; n != null; n = n.getParent()) if (!n.isVisible()) return false;
        return true;
    }

    /** Linear meter value of this frame, see {@link Meters}. */
    public float meter(int index) { return index >= 0 && index < meters.length ? meters[index] : 0f; }

    public MusicState music() { return music; }

    public SessionState session() { return session; }

    public long frame() { return frameCount; }

    /** Spectrum of this frame in dB (source 0 = music, 1 = master). The returned array is reused. */
    public float[] spectrum(int source, int bands) {
        int s = source == 0 ? 0 : 1;
        if (spectrum[s] == null || spectrum[s].length != bands) {
            spectrum[s] = new float[bands];
            spectrumFresh[s] = false;
        }
        if (!spectrumFresh[s]) {
            engine.spectrum(s, spectrum[s]);
            spectrumFresh[s] = true;
        }
        return spectrum[s];
    }

    /** Device status, updated on the JavaFX thread about twice a second. */
    public ReadOnlyObjectProperty<AudioStatus> statusProperty() { return status.getReadOnlyProperty(); }

    /** Why the wanted device is not running, or "". */
    public ReadOnlyObjectProperty<String> lastErrorProperty() { return lastError.getReadOnlyProperty(); }
}
