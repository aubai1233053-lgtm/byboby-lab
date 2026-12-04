package com.bybobylab.ui.recording;

import com.bybobylab.audio.Meters;
import com.bybobylab.mixer.MixerService;
import com.bybobylab.projects.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * The mixer: one channel strip per track - name and colour, insert effects with on / off, pan, fader, level
 * meter, mute / solo / arm - and the master strip with the output fader, the master meters and the output
 * limiter's gain reduction. Strip controls edit the project through the {@link Timeline}; the mixer service
 * sends every move to the engine at once.
 */
final class MixerView extends HBox {
    private final StudioUi ui;
    private final MixerService mixer;
    private final HBox strips = new HBox();
    private final Map<String, ChannelStrip> byId = new LinkedHashMap<>();
    private final MasterStrip master;
    private final Label empty = new Label("No tracks yet");
    private Timeline timeline;
    private Runnable unsubscribe = () -> { };

    MixerView(StudioUi ui) {
        this.ui = ui;
        this.mixer = ui.context.get(MixerService.class);
        getStyleClass().add("rec-mixer");
        strips.getStyleClass().add("rec-strips");
        empty.getStyleClass().add("placeholder-text");
        ScrollPane scroll = new ScrollPane(strips);
        scroll.setFitToHeight(true);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("rec-mixer-scroll");
        HBox.setHgrow(scroll, Priority.ALWAYS);
        master = new MasterStrip();
        getChildren().addAll(scroll, master);
        ui.clock.whileShowing(this, this::frame);
    }

    void setTimeline(Timeline next) {
        unsubscribe.run();
        timeline = next;
        unsubscribe = next == null ? () -> { } : next.addListener(e -> sync());
        sync();
    }

    private void sync() {
        List<Track> tracks = timeline == null ? List.of() : timeline.project().tracks;
        List<String> ids = tracks.stream().map(t -> t.id).toList();
        if (!ids.equals(List.copyOf(byId.keySet()))) {
            Map<String, ChannelStrip> old = new LinkedHashMap<>(byId);
            byId.clear();
            for (String id : ids) byId.put(id, old.containsKey(id) ? old.get(id) : new ChannelStrip(id));
            if (byId.isEmpty()) strips.getChildren().setAll(empty);
            else strips.getChildren().setAll(byId.values());
        }
        String selected = timeline == null ? null : timeline.selection().trackId();
        int index = 1;
        for (Track t : tracks) byId.get(t.id).refresh(t, index++, t.id.equals(selected));
    }

    private void frame() {
        int i = 0;
        for (ChannelStrip strip : byId.values()) strip.meter.update(ui.clock.meter(Meters.TRACK_PEAKS + i++));
        master.frame();
    }

    private static void flag(javafx.scene.Node node, String styleClass, boolean on) {
        if (on) {
            if (!node.getStyleClass().contains(styleClass)) node.getStyleClass().add(styleClass);
        } else {
            node.getStyleClass().remove(styleClass);
        }
    }

    private static String db(double value) { return value <= -79.5 ? "-∞" : String.format(Locale.ROOT, "%+.1f", value); }

    // ------------------------------------------------------------------ one track
    private final class ChannelStrip extends VBox {
        private final String trackId;
        private final Region color = new Region();
        private final Label number = new Label(), name = new Label();
        private final Button fx = new Button("FX");
        private final ToggleButton fxOn = Controls.iconToggle(Icons.POWER, "Insert effects on / off");
        private final Knob pan = new Knob(null, -1.0, 1.0, 0.0, 32);
        private final Slider fader = Controls.fader(Orientation.VERTICAL);
        private final LevelMeter meter = new LevelMeter(Orientation.VERTICAL);
        private final Label gain = Controls.readout("0.0");
        private final ToggleButton mute = Controls.ledToggle("M"), solo = Controls.ledToggle("S"), arm = Controls.ledToggle("R");
        private final Tooltip nameTip = new Tooltip();
        private boolean updating;

        ChannelStrip(String trackId) {
            Tooltip.install(name, nameTip);
            this.trackId = trackId;
            getStyleClass().add("rec-strip");
            color.getStyleClass().add("rec-strip-color");
            number.getStyleClass().add("rec-strip-number");
            name.getStyleClass().add("rec-strip-name");
            name.setMaxWidth(Double.MAX_VALUE);
            name.setAlignment(Pos.CENTER);
            fx.getStyleClass().addAll("led-toggle", "rec-fx");
            fx.setFocusTraversable(false);
            fx.setTooltip(new Tooltip("Insert effects of this track: opens the pedalboard, amplifier and cabinet editor. Right-click for presets and remove."));
            fx.setOnAction(e -> ui.editTrackFx(trackId, fx));
            fx.setOnContextMenuRequested(e -> {
                ui.fxMenu(trackId).show(fx, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            fxOn.getStyleClass().add("rec-fx-power");
            fxOn.setOnAction(e -> edit(tl -> tl.setTrackRigEnabled(trackId, fxOn.isSelected())));
            HBox effects = new HBox(3, fx, fxOn);
            effects.setAlignment(Pos.CENTER);

            pan.format(v -> Math.abs(v) < 0.005 ? "C" : (v < 0 ? "L" : "R") + Math.round(Math.abs(v) * 100));
            pan.tooltip("Pan. Double-click to centre.");
            pan.setOnUserChange(v -> edit(tl -> mixer.setPan(tl, trackId, v)));
            pan.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> endGesture());
            pan.setFocusTraversable(false);

            fader.valueProperty().addListener((o, a, v) -> { if (!updating) edit(tl -> mixer.setGainDb(tl, trackId, Fx.faderToDb(v.doubleValue()))); });
            fader.setOnMouseReleased(e -> endGesture());
            fader.setOnMouseClicked(e -> { if (e.getClickCount() == 2) fader.setValue(Fx.dbToFader(0.0)); });
            fader.setTooltip(new Tooltip("Track volume. Double-click for 0 dB."));
            meter.setPrefWidth(8);
            HBox level = new HBox(4, new FaderScale(), fader, meter);
            level.setAlignment(Pos.CENTER);
            VBox.setVgrow(level, Priority.ALWAYS);
            gain.getStyleClass().add("rec-strip-readout");
            gain.setMaxWidth(Double.MAX_VALUE);
            gain.setAlignment(Pos.CENTER);

            mute.getStyleClass().add("mute");
            solo.getStyleClass().add("solo");
            arm.getStyleClass().add("record");
            mute.setTooltip(new Tooltip("Mute"));
            solo.setTooltip(new Tooltip("Solo"));
            arm.setTooltip(new Tooltip("Arm for recording (one track at a time: the engine records one input source)."));
            mute.setOnAction(e -> edit(tl -> mixer.setMute(tl, trackId, mute.isSelected())));
            solo.setOnAction(e -> edit(tl -> mixer.setSolo(tl, trackId, solo.isSelected())));
            arm.setOnAction(e -> edit(tl -> tl.setArmed(trackId, arm.isSelected())));
            HBox switches = new HBox(2, mute, solo, arm);
            switches.setAlignment(Pos.CENTER);

            HBox title = new HBox(4, number, name);
            title.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(name, Priority.ALWAYS);
            getChildren().addAll(color, title, effects, pan, level, gain, switches);
            setAlignment(Pos.TOP_CENTER);
            addEventFilter(MouseEvent.MOUSE_PRESSED, e -> { if (timeline != null) timeline.selectTrack(trackId); });
            title.setOnMouseClicked(e -> { if (e.getClickCount() == 2) ui.renameTrack(trackId); });
        }

        private void edit(java.util.function.Consumer<Timeline> change) { if (timeline != null && !updating) change.accept(timeline); }

        private void endGesture() { if (timeline != null) timeline.endGesture(); }

        void refresh(Track t, int index, boolean selected) {
            updating = true;
            try {
                number.setText(Integer.toString(index));
                name.setText(t.name);
                color.setStyle("-fx-background-color: " + t.color + ";");
                double position = Fx.dbToFader(t.gainDb);
                if (Math.abs(fader.getValue() - position) > 1.0e-6) fader.setValue(position);
                gain.setText(db(t.gainDb) + " dB");
                pan.setValue(t.pan);
                mute.setSelected(t.mute);
                solo.setSelected(t.solo);
                arm.setSelected(t.armed);
                fxOn.setSelected(t.hasActiveRig());
                fxOn.setDisable(t.rig == null);
                flag(fx, "active", t.hasActiveRig());
                flag(fx, "bypassed", t.rig != null && !t.rigEnabled);
                flag(this, "selected", selected);
                nameTip.setText(t.name + "\n" + ui.rigSummary(t) + "\nDouble-click to rename");
            } finally {
                updating = false;
            }
        }
    }

    // ------------------------------------------------------------------ master
    private final class MasterStrip extends VBox {
        private final Slider fader = Controls.fader(Orientation.VERTICAL);
        private final LevelMeter left = new LevelMeter(Orientation.VERTICAL), right = new LevelMeter(Orientation.VERTICAL);
        private final Label gain = Controls.readout(""), reduction = Controls.readout("0.0");
        private boolean updating;
        private double heldReduction;
        private int holdFrames;

        MasterStrip() {
            getStyleClass().addAll("rec-strip", "rec-master");
            Region color = new Region();
            color.getStyleClass().addAll("rec-strip-color", "master");
            Label name = new Label("MASTER");
            name.getStyleClass().add("rec-strip-name");
            Label caption = new Label("LIMITER GR");
            caption.getStyleClass().add("rec-meter-tag");
            reduction.getStyleClass().add("rec-strip-readout");
            VBox limiter = new VBox(1, caption, reduction);
            limiter.setAlignment(Pos.CENTER);
            limiter.getStyleClass().add("rec-limiter");
            Tooltip.install(limiter, new Tooltip("Gain reduction of the output safety limiter (-1 dBFS ceiling). If this moves often, lower the master or the tracks."));

            fader.setValue(Fx.dbToFader(mixer.masterGainDb()));
            fader.valueProperty().addListener((o, a, v) -> {
                if (updating) return;
                double db = Fx.faderToDb(v.doubleValue());
                mixer.setMasterGainDb(db);
                gain.setText(db(db) + " dB");
            });
            fader.setOnMouseClicked(e -> { if (e.getClickCount() == 2) fader.setValue(Fx.dbToFader(-6.0)); });
            fader.setTooltip(new Tooltip("Master output level (the same control as in the transport bar). Double-click for -6 dB."));
            // the transport bar and the settings change the same value
            ui.settings.addListener((key, value) -> {
                if (SettingKeys.AUDIO_OUTPUT_GAIN_DB.equals(key)) Fx.run(this::showLevel);
            });
            left.setPrefWidth(8);
            right.setPrefWidth(8);
            HBox meters = new HBox(2, left, right);
            HBox level = new HBox(4, new FaderScale(), fader, meters);
            level.setAlignment(Pos.CENTER);
            VBox.setVgrow(level, Priority.ALWAYS);
            gain.getStyleClass().add("rec-strip-readout");
            gain.setMaxWidth(Double.MAX_VALUE);
            gain.setAlignment(Pos.CENTER);
            Label out = new Label("STEREO OUT");
            out.getStyleClass().add("rec-meter-tag");
            getChildren().addAll(color, name, limiter, level, gain, out);
            setAlignment(Pos.TOP_CENTER);
            showLevel();
        }

        private void showLevel() {
            updating = true;
            double db = mixer.masterGainDb(), position = Fx.dbToFader(db);
            if (Math.abs(fader.getValue() - position) > 1.0e-6 && !fader.isValueChanging() && !fader.isPressed()) fader.setValue(position);
            gain.setText(db(db) + " dB");
            updating = false;
        }

        void frame() {
            left.update(ui.clock.meter(Meters.MASTER_L));
            right.update(ui.clock.meter(Meters.MASTER_R));
            if (ui.clock.meter(Meters.MASTER_CLIP) > 0.5f) {
                left.flagClip();
                right.flagClip();
            }
            double now = Math.min(0.0, ui.clock.meter(Meters.LIMITER_DB));
            if (now <= heldReduction) {  // show the deepest recent reduction long enough to read it
                heldReduction = now;
                holdFrames = 30;
            } else if (holdFrames > 0) {
                holdFrames--;
            } else {
                heldReduction = Math.min(0.0, heldReduction + 0.4);
            }
            String text = String.format(Locale.ROOT, "%.1f dB", Math.abs(heldReduction) < 0.05 ? 0.0 : heldReduction);
            if (!text.equals(reduction.getText())) {
                reduction.setText(text);
                flag(reduction, "text-warn", heldReduction < -0.05);
            }
        }
    }

    // ------------------------------------------------------------------ dB scale beside a fader
    private static final class FaderScale extends Region {
        private static final double[] MARKS = {6, 0, -6, -12, -24, -48};
        private static final Font FONT = Font.font(Theme.FONT_MONO, 9);
        private final Canvas canvas = new Canvas(22, 10);

        FaderScale() {
            canvas.setManaged(false);
            getChildren().add(canvas);
            setMinHeight(0);
            setPrefHeight(80);
            setMinWidth(22);
            setPrefWidth(22);
            setMaxWidth(22);
            heightProperty().addListener((o, a, h) -> draw(h.doubleValue()));
        }

        private void draw(double h) {
            canvas.setHeight(Math.max(1, h));
            GraphicsContext g = canvas.getGraphicsContext2D();
            g.clearRect(0, 0, 22, h);
            double travelTop = 15, travel = h - 30;  // the fader cap is 30 px high: its centre travels between these
            if (travel < 24) return;
            g.setFont(FONT);
            g.setTextAlign(TextAlignment.RIGHT);
            g.setTextBaseline(VPos.CENTER);
            double bottom = Math.round(travelTop + travel) + 0.5, previous = -100;
            for (double mark : MARKS) {
                double y = Math.round(travelTop + (1.0 - Fx.dbToFader(mark)) * travel) + 0.5;
                if (y - previous < 11 || bottom - y < 9) continue;  // a short fader has no room for every mark
                previous = y;
                g.setStroke(mark == 0 ? Theme.TEXT_DIM : Theme.LINE);
                g.setLineWidth(1);
                g.strokeLine(18, y, 22, y);
                g.setFill(mark == 0 ? Theme.TEXT_DIM : Theme.TEXT_FAINT);
                g.fillText(mark > 0 ? "+" + (int) mark : Integer.toString((int) Math.abs(mark)), 16, y);
            }
            g.setStroke(Theme.LINE);
            g.strokeLine(18, bottom, 22, bottom);
            g.setFill(Theme.TEXT_FAINT);
            g.fillText("∞", 16, bottom);
        }
    }
}
