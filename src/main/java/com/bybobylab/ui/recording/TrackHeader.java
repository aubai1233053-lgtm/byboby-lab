package com.bybobylab.ui.recording;

import com.bybobylab.audio.Meters;
import com.bybobylab.projects.Track;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;

/**
 * The header of one track at the left of the timeline: colour, name, record-arm, mute, solo, stereo-input
 * and FX switches, a volume fader, a pan knob and a level meter that shows the input while the track is
 * armed and the track's output otherwise. Every control edits the project through the {@link Timeline}.
 */
final class TrackHeader extends HBox {
    private final StudioUi ui;
    private final String trackId;
    private final Region colorBar = new Region();
    private final Label name = new Label();
    private final StackPane nameHost = new StackPane();
    private final ToggleButton arm = Controls.ledToggle("R"), mute = Controls.ledToggle("M"), solo = Controls.ledToggle("S"), stereo = Controls.ledToggle("ST");
    private final Button fx = new Button("FX");
    private final Slider fader = Controls.fader(Orientation.HORIZONTAL);
    private final Label gain = Controls.readout("0.0");
    private final Knob pan = new Knob("PAN", -1.0, 1.0, 0.0, 28);
    private final LevelMeter meter = new LevelMeter(Orientation.VERTICAL);
    private final Tooltip meterTip = new Tooltip();
    private boolean updating, armedNow;

    TrackHeader(StudioUi ui, String trackId) {
        this.ui = ui;
        this.trackId = trackId;
        getStyleClass().add("rec-track-header");
        setMinHeight(TimelineView.TRACK_HEIGHT);
        setPrefHeight(TimelineView.TRACK_HEIGHT);
        setMaxHeight(TimelineView.TRACK_HEIGHT);
        setPrefWidth(TimelineView.HEADER_WIDTH);
        colorBar.getStyleClass().add("rec-track-color");

        name.getStyleClass().add("rec-track-name");
        name.setMaxWidth(Double.MAX_VALUE);
        name.setOnMouseClicked(e -> { if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) beginRename(); });
        Tooltip.install(name, new Tooltip("Double-click to rename"));
        nameHost.getChildren().add(name);
        nameHost.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nameHost, Priority.ALWAYS);

        arm.getStyleClass().add("record");
        mute.getStyleClass().add("mute");
        solo.getStyleClass().add("solo");
        fx.getStyleClass().addAll("led-toggle", "rec-fx");
        fx.setFocusTraversable(false);
        arm.setTooltip(new Tooltip("Arm for recording. A take records the device input chosen in Settings > Audio - guitar, microphone or whatever is plugged in there.\n"
                + "One source is recorded at a time, so arming this track disarms the others."));
        mute.setTooltip(new Tooltip("Mute"));
        solo.setTooltip(new Tooltip("Solo"));
        stereo.setTooltip(new Tooltip("Stereo input: record device inputs 1+2 as one stereo file, without the guitar rig (keyboards, stereo microphones).\n"
                + "Off: record the selected input channel through the live rig, plus the dry DI when \"Record DI\" is on."));
        fx.setTooltip(new Tooltip("Insert effects of this track (pedals, amplifier, cabinet). Right-click for presets, bypass and remove."));
        arm.setOnAction(e -> edit(tl -> tl.setArmed(trackId, arm.isSelected())));
        mute.setOnAction(e -> edit(tl -> tl.setTrackMute(trackId, mute.isSelected())));
        solo.setOnAction(e -> edit(tl -> tl.setTrackSolo(trackId, solo.isSelected())));
        stereo.setOnAction(e -> edit(tl -> tl.setStereoInput(trackId, stereo.isSelected())));
        fx.setOnAction(e -> ui.editTrackFx(trackId, fx));
        fx.setOnContextMenuRequested(e -> {
            ui.fxMenu(trackId).show(fx, e.getScreenX(), e.getScreenY());
            e.consume();
        });

        fader.setPrefWidth(104);
        fader.setTooltip(new Tooltip("Track volume. Double-click for 0 dB."));
        fader.valueProperty().addListener((o, a, v) -> {
            if (!updating) edit(tl -> tl.setTrackGainDb(trackId, Fx.faderToDb(v.doubleValue())));
        });
        fader.setOnMouseReleased(e -> endGesture());
        fader.setOnMouseClicked(e -> { if (e.getClickCount() == 2) fader.setValue(Fx.dbToFader(0.0)); });
        gain.setMinWidth(46);
        gain.getStyleClass().add("rec-small-readout");

        pan.format(v -> Math.abs(v) < 0.005 ? "C" : (v < 0 ? "L" : "R") + Math.round(Math.abs(v) * 100));
        pan.tooltip("Pan. Double-click to centre.");
        pan.setOnUserChange(v -> edit(tl -> tl.setTrackPan(trackId, v)));
        pan.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> endGesture());
        pan.setFocusTraversable(false);

        meter.setMinSize(7, 20);
        meter.setPrefSize(7, 60);
        meter.setMaxWidth(7);
        Tooltip.install(meter, meterTip);

        HBox top = new HBox(6, nameHost, fx);
        top.setAlignment(Pos.CENTER_LEFT);
        HBox switches = new HBox(4, arm, mute, solo, stereo);
        switches.setAlignment(Pos.CENTER_LEFT);
        HBox volume = new HBox(6, fader, gain);
        volume.setAlignment(Pos.CENTER_LEFT);
        VBox main = new VBox(4, top, switches, volume);
        main.getStyleClass().add("rec-track-main");
        HBox.setHgrow(main, Priority.ALWAYS);
        VBox right = new VBox(pan);
        right.setAlignment(Pos.CENTER);
        VBox level = new VBox(meter);
        level.getStyleClass().add("rec-track-meter");
        VBox.setVgrow(meter, Priority.ALWAYS);
        getChildren().addAll(colorBar, main, right, level);
        setAlignment(Pos.CENTER_LEFT);

        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);

        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            Timeline tl = ui.timeline();
            if (tl != null) tl.selectTrack(trackId);
        });
        setOnContextMenuRequested(e -> {
            menu().show(this, e.getScreenX(), e.getScreenY());
            e.consume();
        });
    }

    String trackId() { return trackId; }

    private void edit(java.util.function.Consumer<Timeline> change) {
        Timeline tl = ui.timeline();
        if (tl != null && !updating) change.accept(tl);
    }

    private void endGesture() {
        Timeline tl = ui.timeline();
        if (tl != null) tl.endGesture();
    }

    /** Shows the track's current values; called after every change of the project. */
    void refresh(Track t, boolean selected) {
        updating = true;
        try {
            name.setText(t.name);
            colorBar.setStyle("-fx-background-color: " + t.color + ";");
            arm.setSelected(t.armed);
            mute.setSelected(t.mute);
            solo.setSelected(t.solo);
            stereo.setSelected(t.stereoInput);
            double position = Fx.dbToFader(t.gainDb);
            if (Math.abs(fader.getValue() - position) > 1.0e-6) fader.setValue(position);
            gain.setText(t.gainDb <= -79.5 ? "-∞" : String.format(java.util.Locale.ROOT, "%+.1f", t.gainDb));
            pan.setValue(t.pan);
            pseudo(fx, "active", t.hasActiveRig());
            pseudo(fx, "bypassed", t.rig != null && !t.rigEnabled);
            pseudo(this, "selected", selected);
            armedNow = t.armed;
            meterTip.setText(t.armed ? "Input level (the track is armed). Keep the peaks below the red segment."
                    : "Output level of the track. While the track is armed this meter shows the input instead.");
        } finally {
            updating = false;
        }
    }

    private static void pseudo(javafx.scene.Node node, String styleClass, boolean on) {
        if (on) {
            if (!node.getStyleClass().contains(styleClass)) node.getStyleClass().add(styleClass);
        } else {
            node.getStyleClass().remove(styleClass);
        }
    }

    /** Once per frame: the input level while armed, otherwise the track's output level. */
    void updateMeter(UiClock clock, int trackIndex) {
        meter.update(armedNow ? clock.meter(Meters.INPUT_PEAK) : clock.meter(Meters.TRACK_PEAKS + trackIndex));
        if (armedNow && clock.meter(Meters.INPUT_CLIP) > 0.5f) meter.flagClip();
    }

    private void beginRename() {
        Timeline tl = ui.timeline();
        if (tl == null) return;
        TextField field = new TextField(name.getText());
        field.getStyleClass().add("rec-inline-edit");
        nameHost.getChildren().setAll(field);
        field.requestFocus();
        field.selectAll();
        boolean[] done = {false};
        Runnable commit = () -> {
            if (done[0]) return;
            done[0] = true;
            nameHost.getChildren().setAll(name);
            tl.renameTrack(trackId, field.getText());
        };
        field.setOnAction(e -> commit.run());
        field.focusedProperty().addListener((o, was, is) -> { if (!is) commit.run(); });
        field.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) {
                done[0] = true;
                nameHost.getChildren().setAll(name);
            }
        });
    }

    private ContextMenu menu() {
        ContextMenu menu = new ContextMenu();
        Timeline tl = ui.timeline();
        if (tl == null) return menu;
        MenuItem rename = new MenuItem("Rename...");
        rename.setOnAction(e -> beginRename());
        Menu colour = new Menu("Colour");
        for (String c : Track.PALETTE) {
            MenuItem item = new MenuItem(c);
            Region swatch = new Region();
            swatch.setMinSize(28, 12);
            swatch.setStyle("-fx-background-color: " + c + "; -fx-background-radius: 2;");
            item.setGraphic(swatch);
            item.setText("");
            item.setOnAction(e -> tl.setTrackColor(trackId, c));
            colour.getItems().add(item);
        }
        MenuItem up = new MenuItem("Move up"), down = new MenuItem("Move down");
        int index = tl.project().indexOf(trackId);
        up.setDisable(index <= 0);
        down.setDisable(index < 0 || index >= tl.project().tracks.size() - 1);
        up.setOnAction(e -> tl.moveTrack(trackId, index - 1));
        down.setOnAction(e -> tl.moveTrack(trackId, index + 1));
        Menu effects = new Menu("Insert effects");
        effects.getItems().addAll(ui.fxMenu(trackId).getItems());
        MenuItem delete = new MenuItem("Delete track");
        delete.setOnAction(e -> ui.deleteTrack(trackId));
        menu.getItems().addAll(rename, colour, effects, new SeparatorMenuItem(), up, down, new SeparatorMenuItem(), delete);
        return menu;
    }
}
