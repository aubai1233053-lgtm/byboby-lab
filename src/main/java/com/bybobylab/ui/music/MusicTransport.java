package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.TransportController;
import java.util.List;
import java.util.function.Supplier;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;

/**
 * Connects the application's transport bar to the music player, and is the place where the player is
 * driven from the display clock: once per frame it hands the engine's music state to
 * {@code PlaybackService.tick} - whichever workspace is showing - and mirrors the result into the properties
 * the transport bar reads. Messages from the player (no output device, unplayable file) become toasts.
 */
final class MusicTransport implements TransportController {
    private final MusicUi ui;
    private final Supplier<List<Track>> whenQueueEmpty;
    private final ReadOnlyBooleanWrapper playing = new ReadOnlyBooleanWrapper(false);
    private final ReadOnlyBooleanWrapper recording = new ReadOnlyBooleanWrapper(false);
    private final ReadOnlyDoubleWrapper position = new ReadOnlyDoubleWrapper(0);
    private final ReadOnlyDoubleWrapper duration = new ReadOnlyDoubleWrapper(0);
    private final ReadOnlyStringWrapper title = new ReadOnlyStringWrapper("");
    private String lastMessage = "";
    private long lastMessageAt;

    /**
     * @param whenQueueEmpty what Play starts when nothing has been queued yet (the tracks of the page in view)
     */
    MusicTransport(MusicUi ui, Supplier<List<Track>> whenQueueEmpty) {
        this.ui = ui;
        this.whenQueueEmpty = whenQueueEmpty;
        ui.playback.addMessageListener(this::showMessage);
        ui.clock.onFrame(this::frame);
        frame();
    }

    private void frame() {
        ui.playback.tick(ui.clock.music());
        playing.set(ui.playback.isPlaying());
        position.set(ui.playback.position());
        duration.set(ui.playback.duration());
        String line = ui.playback.current().map(Track::displayLine).orElse("");
        if (!line.equals(title.get())) title.set(line);
    }

    /** Called from whichever thread the player reports on; the same message is not repeated within two seconds. */
    private void showMessage(String message) {
        synchronized (this) {
            long now = System.currentTimeMillis();
            if (message.equals(lastMessage) && now - lastMessageAt < 2000) return;
            lastMessage = message;
            lastMessageAt = now;
        }
        ui.shell.toast(message, Shell.ToastKind.ERROR);
    }

    @Override
    public void play() {
        if (ui.playback.queue().isEmpty()) {
            List<Track> tracks = whenQueueEmpty.get();
            if (tracks.isEmpty()) tracks = ui.library.allTracks();
            if (tracks.isEmpty()) {
                ui.shell.toast("There is nothing to play yet - import music into the library first.", Shell.ToastKind.INFO);
                return;
            }
            ui.playback.playNow(tracks, 0);
        } else {
            ui.playback.play();
        }
    }

    @Override public void pause() { ui.playback.pause(); }

    @Override public void stop() { ui.playback.stop(); }

    @Override public void previous() { ui.playback.previous(); }

    @Override public void next() { ui.playback.next(); }

    @Override public void toggleRecord() {}  // the music player does not record; canRecord() is false

    @Override public void seek(double seconds) { ui.playback.seek(seconds); }

    @Override public boolean canRecord() { return false; }

    @Override public ReadOnlyBooleanProperty playingProperty() { return playing.getReadOnlyProperty(); }

    @Override public ReadOnlyBooleanProperty recordingProperty() { return recording.getReadOnlyProperty(); }

    @Override public ReadOnlyDoubleProperty positionProperty() { return position.getReadOnlyProperty(); }

    @Override public ReadOnlyDoubleProperty durationProperty() { return duration.getReadOnlyProperty(); }

    @Override public ReadOnlyStringProperty titleProperty() { return title.getReadOnlyProperty(); }
}
