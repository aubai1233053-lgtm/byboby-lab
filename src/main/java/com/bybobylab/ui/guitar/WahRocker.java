package com.bybobylab.ui.guitar;

import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.ui.controls.Theme;
import java.util.Locale;
import java.util.function.Consumer;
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
import javafx.scene.paint.Stop;

/**
 * The treadle of a wah pedal, seen from the side, bound to the effect's "position" parameter: heel down
 * at the minimum, toe down at the maximum.
 *
 * <p>Interaction: drag up / down (or left / right) to rock the pedal, hold Shift for fine movement, mouse
 * wheel, arrow keys when focused, double-click for the default position. As with the knobs, only changes
 * made by the user are reported; {@link #setValue} updates the picture silently.
 */
final class WahRocker extends VBox {
    private static final double W = 110, H = 44;

    private final ParamDesc desc;
    private final Consumer<Float> onUserChange;
    private final Color accent;
    private final Canvas canvas = new Canvas(W, H);
    private final Label title = new Label();
    private double value;
    private double dragStartX, dragStartY, dragStartPosition;

    WahRocker(ParamDesc desc, float initial, Consumer<Float> onUserChange, Color accent) {
        this.desc = desc;
        this.onUserChange = onUserChange;
        this.accent = accent == null ? Theme.ACCENT : accent;
        this.value = desc.clamp(initial);
        getStyleClass().add("wah-rocker");
        setAlignment(Pos.TOP_CENTER);
        setSpacing(1);
        setFocusTraversable(true);
        title.getStyleClass().add("knob-title");
        getChildren().addAll(title, canvas);
        Tooltip.install(this, new Tooltip("Rock the pedal: drag, mouse wheel or arrow keys. Heel down is dark, toe down is bright. Double-click resets."));

        canvas.setOnMousePressed(e -> {
            requestFocus();
            dragStartX = e.getScreenX();
            dragStartY = e.getScreenY();
            dragStartPosition = position();
            if (e.getClickCount() == 2) userSet(desc.def());
            e.consume();
        });
        canvas.setOnMouseDragged(e -> {
            double travel = e.isShiftDown() ? 900.0 : 140.0;
            double moved = (dragStartY - e.getScreenY()) + (e.getScreenX() - dragStartX);
            userSet(fromPosition(dragStartPosition + moved / travel));
            e.consume();
        });
        canvas.setOnMouseReleased(javafx.event.Event::consume);
        setOnScroll(e -> {
            double direction = Math.signum(e.getDeltaY() != 0 ? e.getDeltaY() : e.getDeltaX());
            userSet(fromPosition(position() + direction * (e.isShiftDown() ? 0.005 : 0.04)));
            e.consume();
        });
        setOnKeyPressed(e -> {
            KeyCode k = e.getCode();
            if (k == KeyCode.UP || k == KeyCode.RIGHT) userSet(fromPosition(position() + 0.02));
            else if (k == KeyCode.DOWN || k == KeyCode.LEFT) userSet(fromPosition(position() - 0.02));
            else if (k == KeyCode.HOME || k == KeyCode.DELETE) userSet(desc.def());
            else return;
            e.consume();
        });
        focusedProperty().addListener((o, was, is) -> draw());
        refresh();
    }

    /** Sets the value without notifying the change handler. */
    void setValue(float v) {
        double c = desc.clamp(v);
        if (c == value) return;
        value = c;
        refresh();
    }

    private void userSet(double v) {
        double c = desc.clamp((float) v);
        if (c == value) return;
        value = c;
        refresh();
        onUserChange.accept((float) c);
    }

    private double position() { return (value - desc.min()) / (desc.max() - desc.min()); }

    private double fromPosition(double p) { return desc.min() + (desc.max() - desc.min()) * Math.max(0.0, Math.min(1.0, p)); }

    private void refresh() {
        String unit = desc.unit() == null || desc.unit().isEmpty() ? "" : " " + desc.unit();
        double p = position();
        title.setText(String.format(Locale.ROOT, "PEDAL  %.0f%s%s", value, unit, p < 0.15 ? "  HEEL" : p > 0.85 ? "  TOE" : ""));
        draw();
    }

    private void draw() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, W, H);
        double p = position();

        // base plate with rubber feet; the slot in it fills up to the current position
        double baseY = H - 15;
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Color.web("#5d6877")), new Stop(1, Color.web("#262d38"))));
        g.fillRoundRect(5, baseY, W - 10, 11, 5, 5);
        g.setFill(Theme.BG0);
        g.fillRoundRect(11, H - 4, 16, 4, 2, 2);
        g.fillRoundRect(W - 27, H - 4, 16, 4, 2, 2);
        g.fillRoundRect(11, baseY + 4, W - 22, 3.5, 2, 2);
        g.setFill(accent);
        g.fillRoundRect(11, baseY + 4, Math.max(2, (W - 22) * p), 3.5, 2, 2);

        // treadle: pivots in the middle; the toe (right) goes down as the position rises
        double pivotX = W * 0.5, pivotY = baseY - 5, angle = -11 + 22 * p;
        g.setFill(Color.web("#161b22"));
        g.fillPolygon(new double[] {pivotX - 8, pivotX + 8, pivotX + 4, pivotX - 4}, new double[] {baseY + 1, baseY + 1, pivotY - 2, pivotY - 2}, 4);  // hinge block
        g.save();
        g.translate(pivotX, pivotY);
        g.rotate(angle);
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Color.web("#c3ccd7")), new Stop(1, Color.web("#5b6676"))));
        g.fillRoundRect(-46, -7, 94, 8, 5, 5);                                         // cast metal rocker
        g.setFill(Color.web("#05070a"));
        g.fillRoundRect(-43, -13, 88, 7, 3, 3);                                        // ribbed rubber tread
        g.setStroke(isFocused() ? accent.brighter() : Color.web("#566273"));
        g.setLineWidth(1.2);
        for (double x = -38; x <= 40; x += 6) g.strokeLine(x, -11.5, x, -7.5);
        g.setFill(accent);                                                             // toe marker
        g.fillRoundRect(39, -5.5, 6, 4.5, 2, 2);
        g.restore();
        g.setFill(Theme.TEXT);
        g.fillOval(pivotX - 2.2, pivotY - 2.2, 4.4, 4.4);                              // hinge pin
    }
}
