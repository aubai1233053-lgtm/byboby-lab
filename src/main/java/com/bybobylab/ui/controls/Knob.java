package com.bybobylab.ui.controls;

import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.StrokeLineCap;

/**
 * Rotary knob.
 *
 * <p>Interaction: drag vertically (hold Shift for fine adjustment), mouse wheel, arrow keys when focused,
 * double-click to return to the default value. {@link #setOnUserChange} is notified only for changes made
 * by the user; programmatic {@link #setValue} calls update the display silently, which is what a preset
 * load wants. A skew below 1 gives more travel to the low end of the range (frequencies, times).
 */
public final class Knob extends VBox {
    private static final double START_ANGLE = 225.0, SWEEP = 270.0;

    private final DoubleProperty value = new SimpleDoubleProperty(this, "value");
    private final double min, max, def;
    private double skew = 1.0;
    private boolean integer;
    private String unit = "";
    private int decimals = -1;
    private DoubleFunction<String> formatter;
    private DoubleConsumer onUserChange;
    private Color accent = Theme.ACCENT;
    private final Canvas canvas;
    private final Label title = new Label();
    private final Label readout = new Label();
    private double dragStartY, dragStartPosition;

    public Knob(String label, double min, double max, double defaultValue) { this(label, min, max, defaultValue, 46); }

    public Knob(String label, double min, double max, double defaultValue, double size) {
        this.min = min;
        this.max = max > min ? max : min + 1;
        this.def = clamp(defaultValue);
        this.canvas = new Canvas(size, size);
        getStyleClass().add("knob");
        setAlignment(Pos.TOP_CENTER);
        setSpacing(2);
        title.setText(label == null ? "" : label);
        title.getStyleClass().add("knob-title");
        readout.getStyleClass().add("knob-readout");
        if (label != null && !label.isEmpty()) getChildren().add(title);
        getChildren().addAll(canvas, readout);
        setFocusTraversable(true);
        value.set(this.def);
        value.addListener((obs, old, v) -> {
            double c = clamp(v.doubleValue());
            if (c != v.doubleValue()) value.set(c);
            else refresh();
        });
        focusedProperty().addListener((obs, was, is) -> draw());
        disabledProperty().addListener((obs, was, is) -> draw());

        canvas.setOnMousePressed(e -> {
            requestFocus();
            dragStartY = e.getScreenY();
            dragStartPosition = position();
            if (e.getClickCount() == 2) userSet(def);
            e.consume();
        });
        canvas.setOnMouseDragged(e -> {
            double travel = e.isShiftDown() ? 1100.0 : 190.0;
            userSet(fromPosition(dragStartPosition + (dragStartY - e.getScreenY()) / travel));
            e.consume();
        });
        setOnScroll(e -> {
            if (isDisabled()) return;
            double step = (e.isShiftDown() ? 0.002 : 0.012) * Math.signum(e.getDeltaY() != 0 ? e.getDeltaY() : e.getDeltaX());
            userSet(integer ? value.get() + Math.signum(step) : fromPosition(position() + step));
            e.consume();
        });
        setOnKeyPressed(e -> {
            KeyCode k = e.getCode();
            if (k == KeyCode.UP || k == KeyCode.RIGHT) userSet(integer ? value.get() + 1 : fromPosition(position() + 0.01));
            else if (k == KeyCode.DOWN || k == KeyCode.LEFT) userSet(integer ? value.get() - 1 : fromPosition(position() - 0.01));
            else if (k == KeyCode.DELETE || k == KeyCode.HOME) userSet(def);
            else return;
            e.consume();
        });
        refresh();
    }

    // ------------------------------------------------------------------ configuration (fluent)
    public Knob skew(double skew) {
        this.skew = skew > 0 ? skew : 1.0;
        refresh();
        return this;
    }

    public Knob unit(String unit) {
        this.unit = unit == null ? "" : unit;
        refresh();
        return this;
    }

    public Knob decimals(int decimals) {
        this.decimals = decimals;
        refresh();
        return this;
    }

    /** Snaps to whole numbers (semitones, steps). */
    public Knob integer(boolean integer) {
        this.integer = integer;
        refresh();
        return this;
    }

    /** Custom text for the readout. */
    public Knob format(DoubleFunction<String> formatter) {
        this.formatter = formatter;
        refresh();
        return this;
    }

    public Knob accent(Color accent) {
        this.accent = accent == null ? Theme.ACCENT : accent;
        draw();
        return this;
    }

    public Knob tooltip(String text) {
        Tooltip.install(this, new Tooltip(text));
        return this;
    }

    public void setOnUserChange(DoubleConsumer handler) { this.onUserChange = handler; }

    // ------------------------------------------------------------------ value
    public DoubleProperty valueProperty() { return value; }

    public double getValue() { return value.get(); }

    /** Sets the value without notifying the user-change handler. */
    public void setValue(double v) { value.set(clamp(integer ? Math.rint(v) : v)); }

    public double getDefault() { return def; }

    private void userSet(double v) {
        if (isDisabled()) return;
        double c = clamp(integer ? Math.rint(v) : v);
        if (c == value.get()) return;
        value.set(c);
        if (onUserChange != null) onUserChange.accept(c);
    }

    private double clamp(double v) { return Double.isNaN(v) ? def : Math.max(min, Math.min(max, v)); }

    /** 0..1 position of the pointer for the current value. */
    private double position() { return Math.pow((value.get() - min) / (max - min), skew); }

    private double fromPosition(double p) {
        p = Math.max(0.0, Math.min(1.0, p));
        return min + (max - min) * Math.pow(p, 1.0 / skew);
    }

    // ------------------------------------------------------------------ rendering
    private void refresh() {
        readout.setText(text(value.get()));
        draw();
    }

    private String text(double v) {
        if (formatter != null) return formatter.apply(v);
        String number;
        if (integer) {
            number = String.format(Locale.ROOT, "%d", Math.round(v));
        } else {
            int d = decimals >= 0 ? decimals : (max - min >= 100 ? 0 : (max - min >= 10 ? 1 : 2));
            number = String.format(Locale.ROOT, "%." + d + "f", v);
        }
        return unit.isEmpty() ? number : number + " " + unit;
    }

    private void draw() {
        double s = canvas.getWidth();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, s, s);
        g.setGlobalAlpha(isDisabled() ? 0.4 : 1.0);
        double pad = 3.5, d = s - pad * 2, p = position();

        // value ring: a faint glass track, the lit part with a soft halo under it
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineWidth(3.0);
        g.setStroke(Color.color(1, 1, 1, 0.13));
        g.strokeArc(pad, pad, d, d, START_ANGLE, -SWEEP, ArcType.OPEN);
        if (p > 0.001) {
            g.setLineWidth(6.5);
            g.setStroke(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.22));
            g.strokeArc(pad, pad, d, d, START_ANGLE, -SWEEP * p, ArcType.OPEN);
            g.setLineWidth(3.0);
            g.setStroke(accent);
            g.strokeArc(pad, pad, d, d, START_ANGLE, -SWEEP * p, ArcType.OPEN);
        }

        // the cap: a dark glass dome lit from above
        double inset = pad + 6.5, bd = s - inset * 2;
        g.setFill(Color.color(0, 0, 0, 0.45));
        g.fillOval(inset - 1, inset - 0.5, bd + 2, bd + 2.5);
        g.setFill(new RadialGradient(0, 0, 0.5, 0.18, 0.95, true, CycleMethod.NO_CYCLE,
                new Stop(0, Theme.METAL_HI), new Stop(0.55, Theme.BG3), new Stop(1, Theme.METAL_LO)));
        g.fillOval(inset, inset, bd, bd);
        g.setLineWidth(1.0);
        g.setStroke(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.color(1, 1, 1, 0.55)), new Stop(0.45, Color.color(1, 1, 1, 0.10)), new Stop(1, Color.color(1, 1, 1, 0.03))));
        g.strokeOval(inset + 0.5, inset + 0.5, bd - 1, bd - 1);
        // reflection of the light above
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Color.color(1, 1, 1, 0.26)), new Stop(1, Color.color(1, 1, 1, 0.0))));
        g.fillOval(inset + bd * 0.20, inset + bd * 0.06, bd * 0.60, bd * 0.36);

        double angle = Math.toRadians(START_ANGLE - SWEEP * p), c = s / 2.0, r = bd / 2.0;
        g.setStroke(isFocused() ? accent.brighter() : Theme.TEXT);
        g.setLineWidth(2.2);
        g.strokeLine(c + Math.cos(angle) * r * 0.34, c - Math.sin(angle) * r * 0.34, c + Math.cos(angle) * r * 0.84, c - Math.sin(angle) * r * 0.84);
        g.setGlobalAlpha(1.0);
    }
}
