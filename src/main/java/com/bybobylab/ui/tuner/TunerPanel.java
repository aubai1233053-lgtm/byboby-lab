package com.bybobylab.ui.tuner;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.guitar.RigService;
import com.bybobylab.presets.PresetService;
import com.bybobylab.tuner.Notes;
import com.bybobylab.tuner.TunerFilter;
import com.bybobylab.tuner.TunerService;
import com.bybobylab.tuner.TunerService.Analysis;
import com.bybobylab.tuner.Tuning;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * The tuner view, shared by the GUITAR overlay and the PRACTICE panel: tuning, reference pitch and mute
 * switch, the note heard with a cents needle, the strings of the tuning and a plain-language hint.
 *
 * <p>The engine detects the pitch; {@link TunerFilter} steadies it; {@link TunerService} says which note
 * and string it is. While this view is on screen it counts as an open tuner, so "mute while tuning"
 * silences the live guitar exactly as long as a tuner is visible.
 */
public final class TunerPanel extends VBox {
    /** The live preset and the tuning its description asks for. */
    public record PresetTuning(String presetName, Tuning tuning) {}

    private static final long CLOSE_AFTER_MILLIS = 250;

    private final TunerService tuner;
    private final UiClock clock;
    private final Supplier<Optional<PresetTuning>> preset;
    private final TunerFilter filter = new TunerFilter();

    private final ComboBox<Tuning> tuningBox = new ComboBox<>();
    private final Label tuningNotes = Controls.caption("");
    private final ToggleButton mute = Controls.ledToggle("MUTE WHILE TUNING");
    private final Spinner<Integer> reference = new Spinner<>();
    private final Label note = new Label("-");
    private final Label octave = new Label("");
    private final Label hz = Controls.readout("");
    private final Label cents = new Label("");
    private final CentsMeter meter = new CentsMeter();
    private final HBox strings = new HBox(6);
    private final List<Label> stringChips = new ArrayList<>();
    private final Label hint = Controls.caption("");
    private final Label suggestion = Controls.caption("");
    private final Button useSuggestion = Controls.button("Use it", null);
    private final HBox suggestionRow;

    private boolean updating, open;
    private long lastShownAt;
    private Tuning suggested;

    private final boolean compact;

    public TunerPanel(TunerService tuner, UiClock clock, Supplier<Optional<PresetTuning>> preset, boolean compact) {
        this.compact = compact;
        this.tuner = tuner;
        this.clock = clock;
        this.preset = preset == null ? Optional::empty : preset;
        getStyleClass().addAll("tuner", compact ? "tuner-compact" : "tuner-wide");
        setSpacing(compact ? 8 : 10);

        // ---- settings row ----
        tuningBox.getItems().setAll(Tuning.ALL);
        tuningBox.setPrefWidth(compact ? 200 : 250);
        tuningBox.setMaxWidth(Double.MAX_VALUE);
        tuningBox.setOnAction(e -> {
            if (!updating && tuningBox.getValue() != null) tuner.setTuning(tuningBox.getValue());
        });
        mute.setTooltip(new Tooltip("While a tuner is on screen your guitar is silent in the speakers. Recordings and the looper still get it."));
        mute.setOnAction(e -> {
            if (!updating) tuner.setMuteWhileTuning(mute.isSelected());
        });
        HBox muteBox = new HBox(mute);
        muteBox.setMinWidth(Region.USE_PREF_SIZE);
        reference.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory((int) Notes.MIN_REFERENCE, (int) Notes.MAX_REFERENCE, 440));
        reference.setEditable(true);
        reference.setPrefWidth(80);
        reference.setTooltip(new Tooltip("Reference pitch of A4 in Hz. 440 unless you tune to a recording or a piano that is not at 440."));
        reference.valueProperty().addListener((o, a, v) -> {
            if (!updating && v != null) tuner.setReference(v);
        });
        Label a4 = Controls.heading("A4 (Hz)");
        HBox referenceBox = new HBox(6, a4, reference);
        referenceBox.setAlignment(Pos.CENTER_LEFT);
        referenceBox.setMinWidth(Region.USE_PREF_SIZE);

        // ---- note display ----
        note.getStyleClass().add("tuner-note");
        octave.getStyleClass().add("tuner-octave");
        cents.getStyleClass().add("tuner-cents");
        HBox noteRow = new HBox(2, note, octave);
        noteRow.setAlignment(Pos.BASELINE_LEFT);
        VBox noteBox = new VBox(0, noteRow, cents, hz);
        noteBox.setMinWidth(compact ? 84 : 108);
        noteBox.setAlignment(Pos.CENTER_LEFT);
        Pane meterWell = new Pane(meter);
        meterWell.getStyleClass().addAll("well", "tuner-meter");
        meterWell.setPrefHeight(compact ? 78 : 96);
        meterWell.setMinHeight(compact ? 78 : 96);
        meterWell.setMinWidth(150);
        meter.widthProperty().bind(meterWell.widthProperty());
        meter.heightProperty().bind(meterWell.heightProperty());
        HBox.setHgrow(meterWell, Priority.ALWAYS);
        HBox display = new HBox(12, noteBox, meterWell);
        display.setAlignment(Pos.CENTER_LEFT);

        strings.getStyleClass().add("tuner-strings");
        strings.setAlignment(Pos.CENTER_LEFT);

        useSuggestion.setOnAction(e -> {
            if (suggested != null) tuner.setTuning(suggested);
        });
        suggestion.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(suggestion, Priority.ALWAYS);
        useSuggestion.setMinWidth(Region.USE_PREF_SIZE);
        tuningNotes.setWrapText(false);
        tuningNotes.setMinWidth(Region.USE_PREF_SIZE);
        suggestionRow = new HBox(8, suggestion, useSuggestion);

        suggestionRow.setAlignment(Pos.CENTER_LEFT);
        suggestionRow.getStyleClass().add("tuner-suggestion");
        Fx.setShown(suggestionRow, false);

        if (compact) {
            HBox top = new HBox(8, tuningBox, referenceBox);
            top.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(tuningBox, Priority.ALWAYS);
            tuningBox.setMinWidth(110);
            strings.setSpacing(4);

            getChildren().addAll(top, Controls.row(8, tuningNotes, Controls.spacer(), muteBox), display, strings, hint, suggestionRow);
        } else {
            HBox top = new HBox(10, tuningBox, tuningNotes, Controls.spacer(), referenceBox, muteBox);
            top.setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(top, display, strings, hint, suggestionRow);
        }

        showSettings();
        tuner.addChangeListener(() -> Fx.run(this::showSettings));
        clock.whileShowing(this, this::frame);
        // a view that is no longer drawn (workspace switched, overlay closed) stops counting as an open tuner
        clock.onFrame(() -> {
            if (open && System.currentTimeMillis() - lastShownAt > CLOSE_AFTER_MILLIS) {
                open = false;
                tuner.viewClosed(this);
                filter.reset();
            }
        });
    }

    /** A panel wired to the context's tuner and, when the guitar module is present, to the live preset. */
    public static TunerPanel forContext(AppContext context, boolean compact) {
        Optional<RigService> rig = context.find(RigService.class);
        Optional<PresetService> presets = context.find(PresetService.class);
        Supplier<Optional<PresetTuning>> preset = () -> {
            try {
                if (rig.isEmpty() || presets.isEmpty()) return Optional.empty();
                String id = rig.get().currentPresetId();
                if (id == null || id.isEmpty()) return Optional.empty();
                return presets.get().find(id).flatMap(p -> Tuning.fromDescription(p.description()).map(t -> new PresetTuning(p.name(), t)));
            } catch (RuntimeException e) {
                return Optional.empty();
            }
        };
        return new TunerPanel(TunerService.of(context), context.get(UiClock.class), preset, compact);
    }

    // ------------------------------------------------------------------ settings
    private void showSettings() {
        updating = true;
        try {
            Tuning t = tuner.tuning();
            tuningBox.setValue(t);
            tuningNotes.setText(t.chromatic() ? "Shows the nearest note" : t.noteList());
            mute.setSelected(tuner.muteWhileTuning());
            reference.getValueFactory().setValue((int) Math.round(tuner.reference()));
            rebuildStrings(t);
        } finally {
            updating = false;
        }
        refreshSuggestion();
    }

    private void rebuildStrings(Tuning t) {
        strings.getChildren().clear();
        stringChips.clear();
        for (int i = 0; i < t.strings().size(); i++) {
            String name = Notes.name(t.strings().get(i), t.flats());
            Label chip = new Label(compact ? name : (6 - i) + "  " + name);
            chip.getStyleClass().add("tuner-string");
            chip.setMinWidth(Region.USE_PREF_SIZE);
            chip.setTooltip(new Tooltip("String " + (6 - i) + ": " + Notes.nameWithOctave(t.strings().get(i), t.flats())
                    + String.format(Locale.ROOT, " (%.2f Hz)", Notes.frequency(t.strings().get(i), tuner.reference()))));
            stringChips.add(chip);
            strings.getChildren().add(chip);
        }
        Fx.setShown(strings, !t.chromatic());
    }

    private void refreshSuggestion() {
        Optional<PresetTuning> p = preset.get();
        suggested = p.map(PresetTuning::tuning).filter(t -> !t.equals(tuner.tuning())).orElse(null);
        if (suggested != null) suggestion.setText("“" + p.get().presetName() + "” is meant for " + suggested.name() + ".");
        Fx.setShown(suggestionRow, suggested != null);
    }

    // ------------------------------------------------------------------ display
    private void frame() {
        lastShownAt = System.currentTimeMillis();
        if (!open) {
            open = true;
            tuner.viewOpened(this);
            refreshSuggestion();
        }
        if (clock.frame() % 30 == 0) refreshSuggestion();

        Optional<TunerFilter.Display> shown = filter.feed(tuner.read(), lastShownAt);
        Tuning t = tuner.tuning();
        if (shown.isEmpty()) {
            note.setText("-");
            octave.setText("");
            hz.setText("");
            cents.setText("");
            cents.getStyleClass().removeAll("in-tune", "close", "off");
            note.getStyleClass().remove("held");
            meter.show(Double.NaN, false);
            for (Label chip : stringChips) chip.getStyleClass().removeAll("active", "in-tune");
            hint.setText(idleHint());
            return;
        }
        TunerFilter.Display d = shown.get();
        Analysis a = TunerService.analyse(d.hz(), t, tuner.reference());
        boolean flats = t.flats();
        note.setText(Notes.name(a.midi(), flats));
        octave.setText(Integer.toString(Notes.octave(a.midi())));
        hz.setText(String.format(Locale.ROOT, "%.2f Hz", d.hz()));
        long c = Math.round(a.cents());
        cents.setText((c > 0 ? "+" : c < 0 ? "−" : "") + Math.abs(c) + " ¢");
        cents.getStyleClass().removeAll("in-tune", "close", "off");
        cents.getStyleClass().add(a.inTune() ? "in-tune" : Math.abs(a.cents()) <= 15 ? "close" : "off");
        if (d.live()) note.getStyleClass().remove("held");
        else if (!note.getStyleClass().contains("held")) note.getStyleClass().add("held");
        meter.show(a.cents(), d.live());
        for (int i = 0; i < stringChips.size(); i++) {
            Label chip = stringChips.get(i);
            chip.getStyleClass().removeAll("active", "in-tune");
            if (i == a.string()) chip.getStyleClass().add(a.onString() && a.inTune() ? "in-tune" : "active");
        }
        hint.setText(pitchHint(a, t));
    }

    private String idleHint() {
        AudioStatus s = clock.statusProperty().get();
        if (s == null || !s.running()) return "The audio device is not running. Open SETTINGS > Audio and apply your interface.";
        if (!s.hasInput()) return "No input is open. The tuner listens to the guitar input: select your interface in SETTINGS > Audio.";
        return "Play one string at a time and let it ring.";
    }

    private static String pitchHint(Analysis a, Tuning t) {
        if (t.chromatic() || a.string() < 0) return a.inTune() ? "In tune." : direction(a.cents());
        int number = 6 - a.string();
        String target = Notes.nameWithOctave(a.stringMidi(), t.flats());
        if (a.onString()) return a.inTune() ? "String " + number + " (" + target + ") is in tune." : "String " + number + " (" + target + "): " + direction(a.cents());
        return "Nearest string: " + number + " (" + target + "), " + direction(a.stringCents());
    }

    private static String direction(double cents) {
        long c = Math.round(Math.abs(cents));
        return c + (c == 1 ? " cent " : " cents ") + (cents > 0 ? "sharp - tune down." : "flat - tune up.");
    }

    // ------------------------------------------------------------------ the needle
    /** -50 ... +50 cents with a glowing marker that glides to the reading. Drawn on glass: the canvas stays transparent. */
    private static final class CentsMeter extends Canvas {
        private double target = Double.NaN, position;
        private boolean live;

        CentsMeter() {
            widthProperty().addListener((o, a, b) -> draw());
            heightProperty().addListener((o, a, b) -> draw());
        }

        void show(double cents, boolean isLive) {
            target = Double.isNaN(cents) ? Double.NaN : Math.max(-50, Math.min(50, cents));
            live = isLive;
            if (!Double.isNaN(target)) position += (target - position) * 0.35;
            draw();
        }

        private void draw() {
            double w = getWidth(), h = getHeight();
            GraphicsContext g = getGraphicsContext2D();
            g.clearRect(0, 0, w, h);
            if (w < 20 || h < 20) return;
            double left = 14, right = w - 14, base = h - 22, span = right - left;
            java.util.function.DoubleUnaryOperator x = c -> left + (c + 50) / 100.0 * span;

            // in-tune zone
            g.setFill(Color.color(0.25, 0.86, 0.58, 0.14));
            g.fillRoundRect(x.applyAsDouble(-3), 6, x.applyAsDouble(3) - x.applyAsDouble(-3), base - 6, 4, 4);
            // ticks
            for (int c = -50; c <= 50; c += 5) {
                double px = Math.round(x.applyAsDouble(c)) + 0.5;
                boolean major = c % 10 == 0;
                g.setStroke(c == 0 ? Theme.TEXT_DIM : major ? Theme.LINE.brighter() : Theme.LINE);
                g.setLineWidth(c == 0 ? 1.5 : 1);
                g.strokeLine(px, base - (c == 0 ? 30 : major ? 14 : 8), px, base);
            }
            g.setFill(Theme.TEXT_FAINT);
            g.setFont(Font.font(Theme.FONT_UI, 10));
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.TOP);
            for (int c : new int[] {-50, -25, 0, 25, 50}) g.fillText(c == 0 ? "0" : (c > 0 ? "+" : "−") + Math.abs(c), x.applyAsDouble(c), base + 5);
            g.setTextAlign(TextAlignment.LEFT);
            g.fillText("♭", 2, 4);
            g.setTextAlign(TextAlignment.RIGHT);
            g.fillText("♯", w - 2, 4);

            if (Double.isNaN(target)) return;
            double c = position;
            Color color = !live ? Theme.TEXT_FAINT : Math.abs(c) <= 3 ? Theme.OK : Math.abs(c) <= 15 ? Theme.WARN : Theme.DANGER;
            double px = x.applyAsDouble(c);
            if (live) {  // a soft glow: wide, faint strokes under the marker
                for (int i = 3; i >= 1; i--) {
                    g.setStroke(Color.color(color.getRed(), color.getGreen(), color.getBlue(), 0.10 * (4 - i)));
                    g.setLineWidth(3 + i * 4);
                    g.strokeLine(px, 8, px, base);
                }
            }
            g.setStroke(color);
            g.setLineWidth(3);
            g.strokeLine(px, 8, px, base);
            g.setFill(color);
            g.fillOval(px - 5, base - 5, 10, 10);
        }
    }
}
