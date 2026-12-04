package com.bybobylab.ui.music;

import com.bybobylab.playback.EqPreset;
import com.bybobylab.playback.EqualizerService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * The ten-band equalizer: on/off, presets (factory and user), preamp, one slider per engine band and a drawn
 * response curve. Every movement goes straight to the {@link EqualizerService}, which sends it to the engine.
 */
final class EqualizerView extends MusicView {
    private static final double CURVE_MIN_HZ = 20, CURVE_MAX_HZ = 20000, CURVE_RANGE_DB = 15;
    private static final double BAND_Q = 1.41;  // the engine's peaking filters

    private final MusicUi ui;
    private final EqualizerService eq;
    private final ToggleButton power = Controls.ledToggle("ON");
    private final ComboBox<String> presets = new ComboBox<>();
    private final Button save = Controls.button("Save as...", Icons.SAVE), rename = Controls.iconButton(Icons.EDIT, "Rename this user preset"),
            delete = Controls.iconButton(Icons.TRASH, "Delete this user preset"), reset = Controls.button("Reset", Icons.REFRESH);
    private final Slider preamp = slider(EqualizerService.MAX_PREAMP_DB);
    private final Label preampValue = Controls.readout("");
    private final List<Slider> bands = new ArrayList<>();
    private final List<Label> bandValues = new ArrayList<>();
    private final Canvas curve = new Canvas();
    private final ScrollPane root;
    private boolean updating;

    EqualizerView(MusicUi ui) {
        this.ui = ui;
        this.eq = ui.equalizer;
        setTitle("Equalizer");

        power.setTooltip(new Tooltip("Switch the equalizer on or off"));
        power.setOnAction(e -> eq.setEnabled(power.isSelected()));
        presets.setPrefWidth(190);
        presets.setPromptText(EqualizerService.CUSTOM);
        presets.setOnAction(e -> {
            String name = presets.getValue();
            if (!updating && name != null && !name.equals(eq.presetName())) eq.applyPreset(name);
        });
        save.setOnAction(e -> savePreset());
        rename.setOnAction(e -> renamePreset());
        delete.setOnAction(e -> deletePreset());
        reset.setOnAction(e -> eq.reset());
        reset.setTooltip(new Tooltip("Flat response, 0 dB preamp"));
        Label presetLabel = new Label("Preset");
        presetLabel.getStyleClass().add("form-label");
        // a flow, so that the buttons wrap onto a second line in a narrow window instead of disappearing
        FlowPane toolbar = new FlowPane(10, 8, power, presetLabel, presets, save, rename, delete, reset);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        Pane curvePane = new Pane(curve);
        curvePane.getStyleClass().addAll("well", "eq-curve");
        curvePane.setMinHeight(150);
        curvePane.setPrefHeight(190);
        curve.widthProperty().bind(curvePane.widthProperty());
        curve.heightProperty().bind(curvePane.heightProperty());
        curve.widthProperty().addListener((o, a, b) -> drawCurve());
        curve.heightProperty().addListener((o, a, b) -> drawCurve());

        preamp.valueProperty().addListener((o, was, v) -> {
            if (!updating) eq.setPreampDb(round(v.doubleValue()));
        });
        HBox sliders = new HBox(0);
        sliders.setAlignment(Pos.CENTER);
        sliders.getStyleClass().add("eq-sliders");
        sliders.getChildren().add(strip("PRE", preamp, preampValue));
        javafx.scene.control.Separator divider = new javafx.scene.control.Separator(Orientation.VERTICAL);
        divider.getStyleClass().add("eq-divider");
        sliders.getChildren().add(divider);
        List<Float> frequencies = eq.frequencies();
        for (int i = 0; i < eq.bandCount(); i++) {
            int band = i;
            Slider slider = slider(EqualizerService.MAX_GAIN_DB);
            Label value = Controls.readout("");
            slider.valueProperty().addListener((o, was, v) -> {
                if (!updating) eq.setGain(band, round(v.doubleValue()));
            });
            bands.add(slider);
            bandValues.add(value);
            Node strip = strip(frequencyLabel(frequencies.get(i)), slider, value);
            HBox.setHgrow(strip, Priority.ALWAYS);
            sliders.getChildren().add(strip);
        }
        VBox.setVgrow(sliders, Priority.ALWAYS);
        Label advice = Controls.caption("Gains of +/-12 dB per band. Double-click a slider to return it to 0 dB. Boosting several bands raises the level - "
                + "lower the preamp if the master meter shows clipping.");
        advice.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        VBox panel = Controls.panel(null, toolbar, curvePane, sliders, advice);
        panel.setSpacing(14);
        panel.setMaxWidth(980);
        root = new ScrollPane(panel);   // scrolls when the window is too short for curve and sliders
        root.setFitToWidth(true);
        root.setFitToHeight(true);
        root.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        eq.addListener(() -> Fx.run(this::refresh));
        refresh();
    }

    @Override Node node() { return root; }

    @Override boolean searchable() { return false; }

    @Override
    void refresh() {
        updating = true;
        try {
            boolean on = eq.enabled();
            power.setSelected(on);
            power.setText(on ? "ON" : "OFF");
            List<EqPreset> all = eq.presets();
            List<String> names = all.stream().map(EqPreset::name).toList();
            if (!presets.getItems().equals(names)) presets.getItems().setAll(names);
            String current = eq.presetName();
            EqPreset selected = all.stream().filter(p -> p.name().equalsIgnoreCase(current)).findFirst().orElse(null);
            presets.setValue(selected == null ? null : selected.name());
            boolean user = selected != null && !selected.builtIn();
            rename.setDisable(!user);
            delete.setDisable(!user);
            preamp.setValue(eq.preampDb());
            preampValue.setText(db(eq.preampDb()));
            double[] gains = eq.gains();
            for (int i = 0; i < bands.size(); i++) {
                bands.get(i).setValue(gains[i]);
                bandValues.get(i).setText(db(gains[i]));
            }
            setSubtitle((on ? "On" : "Off") + "  ·  " + (selected == null ? EqualizerService.CUSTOM : selected.name()));
        } finally {
            updating = false;
        }
        drawCurve();
    }

    // ------------------------------------------------------------------ presets
    private void savePreset() {
        String current = eq.presetName();
        boolean user = eq.preset(current).map(p -> !p.builtIn()).orElse(false);
        Dialogs.prompt(ui.shell.window(), "Save equalizer preset", "Preset name:", user ? current : "").ifPresent(name -> {
            try {
                EqPreset saved = eq.saveUserPreset(name);
                ui.shell.toast("Preset \"" + saved.name() + "\" saved", Shell.ToastKind.SUCCESS);
            } catch (IllegalArgumentException e) {
                Dialogs.error(ui.shell.window(), "The preset was not saved", e.getMessage());
            }
        });
    }

    private void renamePreset() {
        String current = eq.presetName();
        Dialogs.prompt(ui.shell.window(), "Rename equalizer preset", "New name:", current).ifPresent(name -> {
            try {
                eq.renameUserPreset(current, name);
            } catch (IllegalArgumentException e) {
                Dialogs.error(ui.shell.window(), "The preset was not renamed", e.getMessage());
            }
        });
    }

    private void deletePreset() {
        String current = eq.presetName();
        if (!Dialogs.confirm(ui.shell.window(), "Delete equalizer preset", "Delete the preset \"" + current + "\"?\n\nThe current settings stay as they are.", "Delete")) return;
        try {
            eq.deleteUserPreset(current);
        } catch (IllegalArgumentException e) {
            Dialogs.error(ui.shell.window(), "The preset was not deleted", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ controls
    private static Slider slider(double range) {
        Slider s = new Slider(-range, range, 0);
        s.setOrientation(Orientation.VERTICAL);
        s.getStyleClass().add("eq-slider");
        s.setBlockIncrement(0.5);
        s.setMajorTickUnit(6);
        s.setMinorTickCount(0);
        s.setShowTickMarks(true);
        s.setMinHeight(120);
        s.setPrefHeight(230);
        s.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) s.setValue(0);
        });
        VBox.setVgrow(s, Priority.ALWAYS);
        return s;
    }

    private static Node strip(String caption, Slider slider, Label value) {
        Label name = new Label(caption);
        name.getStyleClass().add("eq-band-label");
        value.setMinWidth(Region.USE_PREF_SIZE);
        value.setAlignment(Pos.CENTER);
        name.setMinWidth(Region.USE_PREF_SIZE);
        VBox box = new VBox(8, value, slider, name);
        box.setAlignment(Pos.CENTER);
        box.setMinWidth(30);
        box.getStyleClass().add("eq-strip");
        return box;
    }

    private static double round(double db) { return Math.round(db * 10.0) / 10.0; }

    private static String db(double value) { return Math.abs(value) < 0.05 ? "0.0" : String.format(Locale.ROOT, "%+.1f", value); }

    /** Band centre as on a hardware graphic equalizer: "31", "250", "1k", "16k" (Hz). */
    private static String frequencyLabel(float hz) {
        if (hz >= 1000) return (hz % 1000 == 0 ? Integer.toString((int) (hz / 1000)) : String.format(Locale.ROOT, "%.1f", hz / 1000)) + "k";
        return Integer.toString(Math.round(hz));
    }

    // ------------------------------------------------------------------ response curve
    /** Combined response in dB at {@code hz}: the preamp plus every band's peaking filter. */
    private double responseDb(double hz, double[] gains, List<Float> frequencies, double preampDb) {
        double total = preampDb;
        for (int i = 0; i < gains.length; i++) {
            if (Math.abs(gains[i]) < 0.01) continue;
            double a = Math.pow(10, gains[i] / 40.0), w = hz / frequencies.get(i), w2 = (1 - w * w) * (1 - w * w);
            double numerator = w2 + Math.pow(a * w / BAND_Q, 2), denominator = w2 + Math.pow(w / (a * BAND_Q), 2);
            total += 10 * Math.log10(numerator / denominator);
        }
        return total;
    }

    private void drawCurve() {
        double w = curve.getWidth(), h = curve.getHeight();
        if (w < 10 || h < 10) return;
        GraphicsContext g = curve.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        double left = 38, right = w - 12, top = 10, bottom = h - 20, plotW = right - left, plotH = bottom - top;
        boolean on = eq.enabled();
        List<Float> frequencies = eq.frequencies();
        double[] gains = eq.gains();
        double preampDb = eq.preampDb();

        g.setFont(Font.font(Theme.FONT_MONO, 10));
        g.setLineWidth(1);
        for (int db = -12; db <= 12; db += 6) {
            double y = Math.round(top + plotH * (0.5 - db / (2 * CURVE_RANGE_DB))) + 0.5;
            g.setStroke(db == 0 ? Theme.LINE : Theme.LINE_SOFT);
            g.strokeLine(left, y, right, y);
            g.setFill(Theme.TEXT_FAINT);
            g.setTextAlign(TextAlignment.RIGHT);
            g.fillText((db > 0 ? "+" : "") + db, left - 6, y + 3.5);
        }
        g.setTextAlign(TextAlignment.CENTER);
        for (double hz : new double[] {50, 100, 200, 500, 1000, 2000, 5000, 10000}) {
            double x = Math.round(left + plotW * position(hz)) + 0.5;
            g.setStroke(Theme.LINE_SOFT);
            g.strokeLine(x, top, x, bottom);
            g.setFill(Theme.TEXT_FAINT);
            g.fillText(hz >= 1000 ? (int) (hz / 1000) + "k" : Integer.toString((int) hz), x, h - 6);
        }

        int points = (int) Math.max(2, plotW / 2);
        double[] xs = new double[points + 2], ys = new double[points + 2];
        for (int i = 0; i < points; i++) {
            double t = i / (double) (points - 1);
            double hz = CURVE_MIN_HZ * Math.pow(CURVE_MAX_HZ / CURVE_MIN_HZ, t);
            double db = Math.max(-CURVE_RANGE_DB, Math.min(CURVE_RANGE_DB, responseDb(hz, gains, frequencies, preampDb)));
            xs[i] = left + plotW * t;
            ys[i] = top + plotH * (0.5 - db / (2 * CURVE_RANGE_DB));
        }
        Color line = on ? Theme.ACCENT : Theme.TEXT_FAINT;
        double zero = top + plotH * 0.5;
        xs[points] = right;
        ys[points] = zero;
        xs[points + 1] = left;
        ys[points + 1] = zero;
        g.setFill(new LinearGradient(0, top, 0, bottom, false, CycleMethod.NO_CYCLE, new Stop(0, line.deriveColor(0, 1, 1, on ? 0.34 : 0.14)),
                new Stop(0.5, line.deriveColor(0, 1, 1, 0.04)), new Stop(1, line.deriveColor(0, 1, 1, on ? 0.34 : 0.14))));
        g.fillPolygon(xs, ys, points + 2);
        g.setStroke(line);
        g.setLineWidth(2);
        g.strokePolyline(xs, ys, points);
        // a dot on the curve at every band centre
        g.setFill(on ? Theme.CYAN : Theme.TEXT_DIM);
        for (int i = 0; i < gains.length; i++) {
            double hz = frequencies.get(i);
            double db = Math.max(-CURVE_RANGE_DB, Math.min(CURVE_RANGE_DB, responseDb(hz, gains, frequencies, preampDb)));
            double x = left + plotW * position(hz), y = top + plotH * (0.5 - db / (2 * CURVE_RANGE_DB));
            g.fillOval(x - 3, y - 3, 6, 6);
        }
        if (!on) {
            g.setFill(Theme.TEXT_FAINT);
            g.setTextAlign(TextAlignment.RIGHT);
            g.fillText("EQUALIZER OFF - the curve is not applied", right - 4, top + 12);
        }
    }

    private static double position(double hz) { return Math.log(hz / CURVE_MIN_HZ) / Math.log(CURVE_MAX_HZ / CURVE_MIN_HZ); }
}
