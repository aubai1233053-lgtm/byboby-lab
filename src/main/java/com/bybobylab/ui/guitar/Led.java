package com.bybobylab.ui.guitar;

import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

/**
 * A small indicator lamp: a dark lens with a glowing core whose brightness can be set continuously
 * (state LEDs are simply fully on or off; signal LEDs follow a level). Colours come from the style
 * classes "cyan", "green", "amber" and "red" in {@code guitar.css}.
 */
final class Led extends StackPane {
    private final Region glow = new Region();
    private double shown;

    Led(String colour, double size) {
        getStyleClass().addAll("led", colour);
        setMinSize(size, size);
        setPrefSize(size, size);
        setMaxSize(size, size);
        glow.getStyleClass().add("led-glow");
        glow.setOpacity(0);
        glow.setMouseTransparent(true);
        getChildren().add(glow);
    }

    void setOn(boolean on) { setLevel(on ? 1.0 : 0.0); }

    /** Brightness 0..1. Repaints only when the visible brightness actually changes. */
    void setLevel(double level) {
        double l = Math.max(0.0, Math.min(1.0, level));
        if (Math.abs(l - shown) < 0.03 && (l > 0) == (shown > 0)) return;
        shown = l;
        glow.setOpacity(l);
    }

    /**
     * Brightness for a linear peak value as the meters report it: dark below -60 dBFS, full from -12 dBFS,
     * falling back smoothly so that short notes remain visible.
     */
    static double brightness(double linearPeak, double previous) {
        double db = linearPeak <= 1.0e-6 ? -120.0 : 20.0 * Math.log10(linearPeak);
        double target = Math.max(0.0, Math.min(1.0, (db + 60.0) / 48.0));
        return target >= previous ? target : Math.max(target, previous - 0.07);
    }
}
