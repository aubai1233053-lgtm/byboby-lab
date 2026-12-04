package com.bybobylab.ui.shell;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.Meters;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Bottom transport bar: play / pause / stop / previous / next / record, position with a seek slider,
 * master volume and the master output meter. It drives whatever {@link TransportController} the active
 * workspace provides; the master section always acts on the engine's output.
 */
final class TransportBar extends HBox {
    private final Button previous = button(Icons.PREVIOUS, "Previous", "");
    private final Button play = button(Icons.PLAY, "Play / Pause (Space)", "play");
    private final Button stop = button(Icons.STOP, "Stop", "");
    private final Button next = button(Icons.NEXT, "Next", "");
    private final Button record = button(Icons.RECORD, "Record", "record");
    private final Label position = new Label("0:00");
    private final Label duration = new Label("0:00");
    private final Label title = new Label("");
    private final Slider seek = new Slider(0, 1, 0);
    private TransportController controller;
    private boolean seeking;
    private final ChangeListener<Boolean> playingListener = (o, was, is) -> showPlaying(is);
    private final ChangeListener<Boolean> recordingListener = (o, was, is) -> showRecording(is);
    private final ChangeListener<String> titleListener = (o, was, is) -> title.setText(is == null ? "" : is);

    TransportBar(UiClock clock, AudioDeviceService devices) {
        getStyleClass().add("transport-bar");

        previous.setOnAction(e -> { if (controller != null) controller.previous(); });
        next.setOnAction(e -> { if (controller != null) controller.next(); });
        stop.setOnAction(e -> { if (controller != null) controller.stop(); });
        play.setOnAction(e -> togglePlay());
        record.setOnAction(e -> { if (controller != null && controller.canRecord()) controller.toggleRecord(); });
        HBox buttons = new HBox(5, previous, play, stop, next, record);
        buttons.setAlignment(Pos.CENTER_LEFT);

        position.getStyleClass().add("transport-time");
        duration.getStyleClass().add("transport-duration");
        VBox time = new VBox(position, duration);
        time.getStyleClass().add("time-display");
        time.setMinWidth(92);

        title.getStyleClass().add("transport-title");
        seek.getStyleClass().add("seek-slider");
        seek.setFocusTraversable(false);
        seek.setOnMousePressed(e -> seeking = true);
        seek.setOnMouseReleased(e -> {
            if (controller != null) controller.seek(seek.getValue());
            seeking = false;
        });
        VBox center = new VBox(4, title, seek);
        center.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(center, Priority.ALWAYS);

        // ---- master section ----
        Label masterCaption = new Label("MASTER");
        masterCaption.getStyleClass().add("status-label");
        Label masterDb = new Label();
        masterDb.getStyleClass().add("readout");
        masterDb.setMinWidth(64);
        Slider master = new Slider(0, 1, Fx.dbToFader(devices.outputGainDb()));
        master.setPrefWidth(120);
        master.setFocusTraversable(false);
        master.setTooltip(new Tooltip("Master output volume"));
        masterDb.setText(Fx.db(devices.outputGainDb()));
        master.valueProperty().addListener((o, a, v) -> {
            double db = Fx.faderToDb(v.doubleValue());
            devices.setOutputGainDb(db);
            masterDb.setText(Fx.db(db));
        });
        master.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) master.setValue(Fx.dbToFader(-6.0));
        });
        LevelMeter left = new LevelMeter(Orientation.HORIZONTAL), right = new LevelMeter(Orientation.HORIZONTAL);
        VBox meters = new VBox(3, left, right);
        meters.setAlignment(Pos.CENTER);
        Tooltip.install(meters, new Tooltip("Master output level (after the output limiter). Click to reset the peak markers."));
        HBox masterBox = new HBox(10, new VBox(2, masterCaption, masterDb), master, meters);
        masterBox.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(buttons, time, center, masterBox);

        clock.whileShowing(this, () -> {
            left.update(clock.meter(Meters.MASTER_L));
            right.update(clock.meter(Meters.MASTER_R));
            if (clock.meter(Meters.MASTER_CLIP) > 0.5f) {
                left.flagClip();
                right.flagClip();
            }
            if (controller == null) return;
            double pos = controller.positionProperty().get(), len = controller.durationProperty().get();
            position.setText(Fx.time(pos));
            duration.setText(len > 0 ? Fx.time(len) : "--:--");
            if (!seeking) {
                seek.setMax(len > 0 ? len : 1);
                seek.setValue(Math.min(pos, seek.getMax()));
            }
            seek.setDisable(len <= 0);
        });
        setController(null);
    }

    void setController(TransportController next) {
        if (controller != null) {
            controller.playingProperty().removeListener(playingListener);
            controller.recordingProperty().removeListener(recordingListener);
            controller.titleProperty().removeListener(titleListener);
        }
        controller = next;
        boolean has = controller != null;
        for (Node n : new Node[] {previous, play, stop, this.next, seek}) n.setDisable(!has);
        record.setDisable(!has || !controller.canRecord());
        previous.setDisable(!has || !controller.canSkip());
        this.next.setDisable(!has || !controller.canSkip());
        if (has) {
            controller.playingProperty().addListener(playingListener);
            controller.recordingProperty().addListener(recordingListener);
            controller.titleProperty().addListener(titleListener);
            showPlaying(controller.playingProperty().get());
            showRecording(controller.recordingProperty().get());
            title.setText(controller.titleProperty().get() == null ? "" : controller.titleProperty().get());
        } else {
            showPlaying(false);
            showRecording(false);
            title.setText("");
            position.setText("0:00");
            duration.setText("--:--");
        }
    }

    void togglePlay() {
        if (controller == null) return;
        if (controller.playingProperty().get()) controller.pause();
        else controller.play();
    }

    TransportController controller() { return controller; }

    private void showPlaying(boolean playing) {
        play.setGraphic(Icons.of(playing ? Icons.PAUSE : Icons.PLAY, 16));
        if (playing) {
            if (!play.getStyleClass().contains("active")) play.getStyleClass().add("active");
        } else {
            play.getStyleClass().remove("active");
        }
    }

    private void showRecording(boolean recording) {
        if (recording) {
            if (!record.getStyleClass().contains("active")) record.getStyleClass().add("active");
        } else {
            record.getStyleClass().remove("active");
        }
    }

    private static Button button(String icon, String tooltip, String extraClass) {
        Button b = new Button();
        b.setGraphic(Icons.of(icon, 16));
        b.getStyleClass().setAll("transport-button");
        if (!extraClass.isEmpty()) b.getStyleClass().add(extraClass);
        b.setTooltip(new Tooltip(tooltip));
        b.setFocusTraversable(false);
        return b;
    }
}
