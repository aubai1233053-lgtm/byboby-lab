package com.bybobylab.ui.recording;

import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The right inspector of the RECORDING workspace: the properties of the selected clip (name, position,
 * gain, fades, source file, takes, re-amping), otherwise of the selected track, otherwise of the project.
 * Fields edit the project through the {@link Timeline} and follow every change made elsewhere.
 */
final class InspectorPane extends VBox {
    private final StudioUi ui;
    private final Consumer<String> onReamp, onDiToTrack;
    private Timeline timeline;
    private Runnable unsubscribe = () -> { };
    private String subject = "";
    private Runnable refresher = () -> { };

    InspectorPane(StudioUi ui, Consumer<String> onReamp, Consumer<String> onDiToTrack) {
        this.ui = ui;
        this.onReamp = onReamp;
        this.onDiToTrack = onDiToTrack;
        setSpacing(10);
        getStyleClass().add("rec-inspector");
        ui.clock.statusProperty().addListener((o, a, s) -> refresher.run());
        refresh();
    }

    void setTimeline(Timeline next) {
        unsubscribe.run();
        timeline = next;
        unsubscribe = next == null ? () -> { } : next.addListener(e -> refresh());
        subject = "";
        refresh();
    }

    /** Shows the right panel for the current selection, rebuilding it only when the subject changes. */
    private void refresh() {
        String now;
        Clip clip = null;
        Track track = null;
        if (timeline == null) {
            now = "none";
        } else {
            String clipId = timeline.selection().primaryClip();
            clip = clipId == null ? null : timeline.project().clip(clipId).orElse(null);
            track = timeline.selectedTrack().orElse(null);
            now = clip != null ? "clip:" + clip.id : track != null ? "track:" + track.id : "project";
        }
        if (!now.equals(subject)) {
            subject = now;
            if (clip != null) buildClip(clip.id);
            else if (track != null) buildTrack(track.id);
            else if (timeline != null) buildProject();
            else {
                refresher = () -> { };
                getChildren().setAll(Controls.heading("Inspector"), Controls.caption("Open or create a project to start recording."));
            }
        }
        refresher.run();
    }

    // ------------------------------------------------------------------ clip
    private void buildClip(String clipId) {
        Timeline tl = timeline;
        TextField name = new TextField();
        commitOnEnter(name, () -> tl.renameClip(clipId, name.getText()));
        TextField start = number(v -> {
            tl.moveClip(clipId, v, null);
            tl.endGesture();
        });
        TextField length = number(v -> tl.project().clip(clipId).ifPresent(c -> {
            tl.trimEnd(clipId, c.start + v);
            tl.endGesture();
        }));
        Label bars = Controls.readout("");
        Label offset = Controls.readout("");
        Slider gain = slider(-24, 18, v -> tl.setClipGainDb(clipId, v), tl);
        gain.setOnMouseClicked(e -> { if (e.getClickCount() == 2) gain.setValue(0); });
        Label gainText = Controls.readout("");
        Slider fadeIn = slider(0, 5, v -> tl.project().clip(clipId).ifPresent(c -> tl.setClipFades(clipId, v, c.fadeOut)), tl);
        Slider fadeOut = slider(0, 5, v -> tl.project().clip(clipId).ifPresent(c -> tl.setClipFades(clipId, c.fadeIn, v)), tl);
        Label fadeInText = Controls.readout(""), fadeOutText = Controls.readout("");
        Label file = Controls.caption(""), signals = Controls.caption("");
        Button reveal = Controls.iconButton(Icons.FOLDER_OPEN, "Show the audio file in Explorer", 14);
        reveal.setOnAction(e -> tl.project().clip(clipId).map(c -> tl.project().resolve(c.file)).ifPresent(ui::showInExplorer));
        VBox takes = new VBox(4);
        Button reamp = Controls.button("Re-amp...", Icons.AMP), di = Controls.button("DI to new track", Icons.WAVEFORM);
        reamp.setMaxWidth(Double.MAX_VALUE);
        di.setMaxWidth(Double.MAX_VALUE);
        reamp.setOnAction(e -> onReamp.accept(clipId));
        di.setOnAction(e -> onDiToTrack.accept(clipId));
        di.setTooltip(new Tooltip("Non-destructive re-amping: puts the dry DI on a new track whose insert effects shape the tone during playback."));
        Button split = Controls.iconButton(Icons.SCISSORS, "Split at the playhead (S)", 14);
        split.setOnAction(e -> tl.split(clipId, ui.studio.position()));
        Button duplicate = Controls.iconButton(Icons.COPY, "Duplicate (Ctrl+D)", 14);
        duplicate.setOnAction(e -> {
            Clip copy = tl.duplicateClip(clipId);
            if (copy != null) tl.selectClip(copy.id, false);
        });
        Button delete = Controls.iconButton(Icons.TRASH, "Delete (Del)", 14);
        delete.setOnAction(e -> tl.deleteClip(clipId));

        offset.getStyleClass().add("rec-small-readout");
        getChildren().setAll(Controls.heading("Clip"), field("Name", name), field("Start", start, bars, "s"), field("Length", length, new Label(""), "s"), offset,
                Controls.heading("Level and fades"), labelled("Gain", gain, gainText), labelled("Fade in", fadeIn, fadeInText), labelled("Fade out", fadeOut, fadeOutText),
                Controls.heading("Source"), new HBox(6, grow(file), reveal), signals,
                Controls.heading("Takes"), takes, reamp, di,
                Controls.row(4, split, duplicate, delete));

        refresher = () -> {
            Clip c = tl.project().clip(clipId).orElse(null);
            Track t = tl.project().trackOfClip(clipId).orElse(null);
            if (c == null || t == null) return;
            show(name, c.name);
            show(start, seconds(c.start));
            show(length, seconds(c.length));
            bars.setText(tl.grid().format(c.start));
            offset.setText("plays the file from " + seconds(c.offset) + " s to " + seconds(c.offset + c.length) + " s");
            if (!gain.isValueChanging() && Math.abs(gain.getValue() - c.gainDb) > 1e-6) gain.setValue(Math.max(-24, c.gainDb));
            gainText.setText(Fx.db(c.gainDb));
            double maxFade = Math.max(0.05, Math.min(10.0, c.length));
            fadeIn.setMax(maxFade);
            fadeOut.setMax(maxFade);
            if (!fadeIn.isValueChanging() && Math.abs(fadeIn.getValue() - c.fadeIn) > 1e-6) fadeIn.setValue(c.fadeIn);
            if (!fadeOut.isValueChanging() && Math.abs(fadeOut.getValue() - c.fadeOut) > 1e-6) fadeOut.setValue(c.fadeOut);
            fadeInText.setText(seconds(c.fadeIn) + " s");
            fadeOutText.setText(seconds(c.fadeOut) + " s");
            Path path = tl.project().resolve(c.file);
            file.setText(sourceLabel(c) + "\n" + (path == null ? c.file : path.getFileName().toString())
                    + (c.fileDuration > 0 ? "  (" + Fx.timeMillis(c.fileDuration) + ")" : ""));
            signals.setText(c.hasDi()
                    ? "Signals: the processed take (as heard) and the dry DI were recorded together. The DI can be re-amped with any tone."
                    : Clip.SOURCE_RECORDING.equals(c.source)
                            ? "Signals: only the processed take exists - \"Record DI\" was off (or the track used stereo input), so this take cannot be re-amped."
                            : "Signals: this clip has no DI recording. Only takes recorded with \"Record DI\" on can be re-amped.");
            reamp.setDisable(!c.hasDi());
            di.setDisable(!c.hasDi());
            List<Clip> all = t.takeGroup(c.takeGroup);
            takes.getChildren().clear();
            if (all.size() < 2) {
                takes.getChildren().add(Controls.caption("One take. Loop recording and re-amping add alternative takes here; the active one plays."));
            } else {
                ToggleGroup group = new ToggleGroup();
                for (Clip take : all) {
                    RadioButton option = new RadioButton("Take " + take.takeNumber + "  " + takeLabel(take));
                    option.setToggleGroup(group);
                    option.setSelected(!take.muted);
                    option.setWrapText(true);
                    option.setOnAction(e -> tl.setActiveTake(take.id));
                    takes.getChildren().add(option);
                }
            }
        };
    }

    private static String sourceLabel(Clip c) {
        return switch (c.source == null ? "" : c.source) {
            case Clip.SOURCE_RECORDING -> "Recorded take" + (c.tone.isBlank() ? "" : " (tone: " + c.tone + ")");
            case Clip.SOURCE_REAMP -> "Re-amped from the DI" + (c.tone.isBlank() ? "" : " (tone: " + c.tone + ")");
            case Clip.SOURCE_DI -> "Dry DI recording";
            default -> "Imported audio";
        };
    }

    private static String takeLabel(Clip c) {
        if (Clip.SOURCE_REAMP.equals(c.source)) return "re-amp" + (c.tone.isBlank() ? "" : ": " + c.tone);
        return c.tone.isBlank() ? "recorded" : "recorded: " + c.tone;
    }

    // ------------------------------------------------------------------ track
    private void buildTrack(String trackId) {
        Timeline tl = timeline;
        TextField name = new TextField();
        commitOnEnter(name, () -> tl.renameTrack(trackId, name.getText()));
        FlowPane colours = new FlowPane(5, 5);
        for (String c : Track.PALETTE) {
            Button swatch = new Button();
            swatch.getStyleClass().add("rec-swatch");
            swatch.setStyle("-fx-background-color: " + c + ";");
            swatch.setFocusTraversable(false);
            swatch.setOnAction(e -> tl.setTrackColor(trackId, c));
            colours.getChildren().add(swatch);
        }
        Label mix = Controls.readout("");
        CheckBox stereo = new CheckBox("Stereo input (device inputs 1+2, no rig)");
        stereo.setWrapText(true);
        stereo.setOnAction(e -> tl.setStereoInput(trackId, stereo.isSelected()));
        CheckBox monitor = new CheckBox("Monitor the input through the speakers");
        monitor.setWrapText(true);
        monitor.setSelected(ui.devices.monitoring());
        monitor.setOnAction(e -> ui.devices.setMonitoring(monitor.isSelected()));
        Label source = Controls.caption("");
        Label effects = Controls.caption("");
        Button edit = Controls.button("Edit effects...", Icons.GUITAR);
        edit.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(edit, Priority.ALWAYS);
        edit.setOnAction(e -> ui.editTrackFx(trackId, edit));
        Button more = Controls.iconButton(Icons.MORE, "Presets, bypass, remove", 14);
        more.setOnAction(e -> ui.fxMenu(trackId).show(more, javafx.geometry.Side.BOTTOM, 0, 2));
        CheckBox effectsOn = new CheckBox("Effects on");
        effectsOn.setOnAction(e -> tl.setTrackRigEnabled(trackId, effectsOn.isSelected()));
        Button up = Controls.iconButton(Icons.CHEVRON_LEFT, "Move the track up", 14), down = Controls.iconButton(Icons.CHEVRON_RIGHT, "Move the track down", 14);
        up.setRotate(90);
        down.setRotate(90);
        up.setOnAction(e -> tl.moveTrack(trackId, tl.project().indexOf(trackId) - 1));
        down.setOnAction(e -> tl.moveTrack(trackId, tl.project().indexOf(trackId) + 1));
        Button delete = Controls.iconButton(Icons.TRASH, "Delete the track", 14);
        delete.setOnAction(e -> ui.deleteTrack(trackId));

        getChildren().setAll(Controls.heading("Track"), field("Name", name), colours, mix,
                Controls.heading("Recording input"), source, stereo, monitor,
                Controls.heading("Insert effects"), effects, new HBox(6, edit, more), effectsOn,
                Controls.row(4, up, down, delete));

        refresher = () -> {
            Track t = tl.project().track(trackId).orElse(null);
            if (t == null) return;
            show(name, t.name);
            mix.setText(String.format(Locale.ROOT, "%s   pan %s%s%s", Fx.db(t.gainDb), Math.abs(t.pan) < 0.005 ? "C" : (t.pan < 0 ? "L" : "R") + Math.round(Math.abs(t.pan) * 100),
                    t.mute ? "   muted" : "", t.solo ? "   solo" : ""));
            stereo.setSelected(t.stereoInput);
            source.setText((t.armed ? "Armed for recording. " : "Not armed. ") + ui.recordingSource()
                    + ". Guitar, vocals or any microphone: the source is whatever is plugged into the input channel chosen in Settings > Audio. The engine records one source at a time.");
            effects.setText(ui.rigSummary(t) + (t.rig == null ? ". With effects on a track, a dry DI clip is re-amped while it plays." : "."));
            effectsOn.setSelected(t.hasActiveRig());
            effectsOn.setDisable(t.rig == null);
            int index = tl.project().indexOf(trackId);
            up.setDisable(index <= 0);
            down.setDisable(index >= tl.project().tracks.size() - 1);
        };
    }

    // ------------------------------------------------------------------ project
    private void buildProject() {
        Timeline tl = timeline;
        Label name = new Label();
        name.getStyleClass().add("subtitle");
        name.setWrapText(true);
        Label facts = Controls.readout(""), recording = Controls.caption("");
        facts.setWrapText(true);
        Button folder = Controls.button("Open project folder", Icons.FOLDER_OPEN);
        folder.setMaxWidth(Double.MAX_VALUE);
        folder.setOnAction(e -> ui.showInExplorer(tl.project().folder()));
        getChildren().setAll(Controls.heading("Project"), name, facts, folder,
                Controls.heading("Recording"), recording,
                Controls.heading("Timeline"), Controls.caption("Upper ruler: drag to set the loop region, click it to switch the loop on or off.\n"
                        + "Lower ruler: click or drag to move the playhead.\n"
                        + "Empty lane: drag to select a time range (used by Punch and by Export).\n"
                        + "Clips: drag to move, drag an edge to trim, S splits at the playhead. Hold Alt to ignore the grid.\n"
                        + "Ctrl+wheel zooms, Shift+wheel scrolls sideways."));
        refresher = () -> {
            Project p = tl.project();
            name.setText(p.name);
            facts.setText(String.format(Locale.ROOT, "%s BPM   %d/4\n%d track%s   %d clip%s\nlength %s", trim(p.tempo), p.beatsPerBar, p.tracks.size(), p.tracks.size() == 1 ? "" : "s",
                    p.clipCount(), p.clipCount() == 1 ? "" : "s", Fx.timeMillis(p.length())));
            double measured = ui.settings.getDouble(SettingKeys.AUDIO_MEASURED_LATENCY_MS, -1), extra = ui.settings.getDouble(SettingKeys.RECORDING_LATENCY_OFFSET_MS, 0);
            recording.setText(ui.recordingSource() + ".\n"
                    + "Format: WAV, " + ui.studio.recorder().bitDepth() + "-bit" + (ui.studio.recorder().bitDepth() == 32 ? " float" : "") + ", at the device rate.\n"
                    + (ui.studio.recorder().recordDi() ? "The dry DI is recorded with every take (re-amping possible)." : "Record DI is off: takes cannot be re-amped later.") + "\n"
                    + "Latency compensation: " + (measured > 0 ? trim(measured) + " ms measured" : "as reported by the driver") + (extra != 0 ? ", " + (extra > 0 ? "+" : "") + trim(extra) + " ms manual" : "") + ".");
        };
    }

    // ------------------------------------------------------------------ small parts
    private static String seconds(double v) { return String.format(Locale.ROOT, "%.3f", v); }

    private static String trim(double v) { return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.1f", v); }

    private static void show(TextField field, String text) {
        if (!field.isFocused() && !text.equals(field.getText())) field.setText(text);
    }

    private static void commitOnEnter(TextField field, Runnable commit) {
        field.setOnAction(e -> {
            commit.run();
            if (field.getParent() != null) field.getParent().requestFocus();
        });
        field.focusedProperty().addListener((o, was, is) -> { if (!is) commit.run(); });
    }

    /** A text field for seconds: commits on Enter or when it loses the focus, ignores anything that is not a number. */
    private TextField number(DoubleConsumer commit) {
        TextField field = new TextField();
        field.getStyleClass().add("rec-number-field");
        field.setPrefColumnCount(7);
        String[] committed = {null};
        Runnable apply = () -> {
            String text = field.getText().trim().replace(',', '.');
            if (text.equals(committed[0])) return;
            committed[0] = text;
            try {
                double v = Double.parseDouble(text);
                if (Double.isFinite(v)) commit.accept(v);
            } catch (NumberFormatException ignored) {
                // the refresh that follows puts the real value back
            }
            refresher.run();
        };
        field.setOnAction(e -> {
            apply.run();
            if (field.getParent() != null) field.getParent().requestFocus();
        });
        field.focusedProperty().addListener((o, was, is) -> {
            if (is) committed[0] = field.getText().trim();
            else apply.run();
        });
        return field;
    }

    private static Slider slider(double min, double max, DoubleConsumer change, Timeline tl) {
        Slider s = new Slider(min, max, Math.max(min, Math.min(max, 0)));
        s.setFocusTraversable(false);
        s.valueProperty().addListener((o, a, v) -> { if (s.isValueChanging() || s.isPressed()) change.accept(v.doubleValue()); });
        s.setOnMouseReleased(e -> {
            change.accept(s.getValue());
            tl.endGesture();
        });
        HBox.setHgrow(s, Priority.ALWAYS);
        return s;
    }

    private static Node field(String label, Node control, Node... extra) {
        Label l = new Label(label);
        l.getStyleClass().add("form-label");
        l.setMinWidth(52);
        HBox row = new HBox(6, l, control);
        for (Node n : extra) row.getChildren().add(n instanceof Label ? n : n);
        row.setAlignment(Pos.CENTER_LEFT);
        if (control instanceof TextField tf && extra.length == 0) HBox.setHgrow(tf, Priority.ALWAYS);
        return row;
    }

    private static Node field(String label, TextField control, Label readout, String unit) {
        Label l = new Label(label);
        l.getStyleClass().add("form-label");
        l.setMinWidth(52);
        Label u = new Label(unit);
        u.getStyleClass().add("faint");
        HBox row = new HBox(6, l, control, u, Controls.spacer(), readout);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Node labelled(String label, Slider slider, Label readout) {
        Label l = new Label(label);
        l.getStyleClass().add("form-label");
        l.setMinWidth(52);
        readout.setMinWidth(62);
        readout.setAlignment(Pos.CENTER_RIGHT);
        HBox row = new HBox(6, l, slider, readout);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Region grow(Region node) {
        HBox.setHgrow(node, Priority.ALWAYS);
        node.setMaxWidth(Double.MAX_VALUE);
        return node;
    }
}
