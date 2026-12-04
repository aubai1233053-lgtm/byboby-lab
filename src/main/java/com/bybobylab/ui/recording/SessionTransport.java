package com.bybobylab.ui.recording;

import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.projects.Project;
import com.bybobylab.recording.Studio;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.util.UiClock;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;

/**
 * What the bottom transport bar controls while the RECORDING workspace is showing: the multitrack session.
 * Play / pause / stop / seek act on the engine's session transport, record starts and stops a take on the
 * armed track, previous / next step through clip edges. State is read once per frame from the shared clock.
 */
final class SessionTransport implements TransportController {
    private final Studio studio;
    private final Runnable toggleRecord;
    private final ReadOnlyBooleanWrapper playing = new ReadOnlyBooleanWrapper(), recording = new ReadOnlyBooleanWrapper();
    private final ReadOnlyDoubleWrapper position = new ReadOnlyDoubleWrapper(), duration = new ReadOnlyDoubleWrapper();
    private final ReadOnlyStringWrapper title = new ReadOnlyStringWrapper("");

    /** @param toggleRecord starts or stops a take and reports problems to the user (provided by the workspace) */
    SessionTransport(Studio studio, UiClock clock, Runnable toggleRecord) {
        this.studio = studio;
        this.toggleRecord = toggleRecord;
        clock.onFrame(() -> update(clock.session()));
    }

    private void update(SessionState s) {
        Studio.RecordState record = studio.recordState();
        boolean rec = record != Studio.RecordState.IDLE || s.recordState() != 0;
        playing.set(studio.sessionOwner() && (s.playing() || rec));
        recording.set(rec);
        Timeline tl = studio.timeline();
        if (tl == null) {
            position.set(0);
            duration.set(0);
            title.set("No project open");
            return;
        }
        Project p = tl.project();
        position.set(studio.sessionOwner() ? s.position() : 0);
        duration.set(Math.max(p.length(), p.loop.valid() ? p.loop.end : 0));
        String text = p.name + (p.dirty() ? "  •  unsaved changes" : "");
        if (s.countingIn()) text = p.name + "  •  count-in";
        else if (rec) text = p.name + "  •  recording" + (p.armedTrack().isPresent() ? " on " + p.armedTrack().get().name : "");
        if (!text.equals(title.get())) title.set(text);
    }

    @Override public void play() { studio.play(); }

    @Override public void pause() { studio.pause(); }

    @Override public void stop() { studio.stop(); }

    @Override public void previous() { studio.previousEdge(); }

    @Override public void next() { studio.nextEdge(); }

    @Override public void toggleRecord() { toggleRecord.run(); }

    @Override public void seek(double seconds) { studio.seek(seconds); }

    @Override public boolean canRecord() { return true; }

    @Override public ReadOnlyBooleanProperty playingProperty() { return playing.getReadOnlyProperty(); }

    @Override public ReadOnlyBooleanProperty recordingProperty() { return recording.getReadOnlyProperty(); }

    @Override public ReadOnlyDoubleProperty positionProperty() { return position.getReadOnlyProperty(); }

    @Override public ReadOnlyDoubleProperty durationProperty() { return duration.getReadOnlyProperty(); }

    @Override public ReadOnlyStringProperty titleProperty() { return title.getReadOnlyProperty(); }
}
