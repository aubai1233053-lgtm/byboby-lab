package com.bybobylab.ui.music;

import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.UiClock;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

/**
 * Spectrum visualizer of the music path, drawn as bars or as a filled line (the {@code ui.visualizer}
 * setting). It reads the engine's post-equalizer spectrum once per display frame from the shared
 * {@link UiClock} while it is showing; levels rise at once and fall back smoothly, with peak marks in bar mode.
 */
final class SpectrumView extends Region {
    /** How the spectrum is drawn. */
    enum Mode {
        BARS, LINE, OFF;

        static Mode fromSetting(String value) {
            if ("line".equalsIgnoreCase(value)) return LINE;
            if ("off".equalsIgnoreCase(value)) return OFF;
            return BARS;
        }
    }

    private static final int BANDS = 40;
    private static final double FLOOR_DB = -72, CEILING_DB = -6, FALL_PER_FRAME = 0.035, PEAK_FALL = 0.012;

    private final UiClock clock;
    private final Canvas canvas = new Canvas();
    private final double[] level = new double[BANDS], peak = new double[BANDS];
    private Mode mode = Mode.BARS;
    private boolean quiet = true;   // everything has fallen to zero and that state has been drawn

    SpectrumView(UiClock clock) {
        this.clock = clock;
        getStyleClass().addAll("well", "spectrum");
        getChildren().add(canvas);
        widthProperty().addListener((o, a, b) -> resizeCanvas());
        heightProperty().addListener((o, a, b) -> resizeCanvas());
        clock.whileShowing(this, this::frame);
    }

    void setMode(Mode newMode) {
        mode = newMode;
        quiet = false;
        draw();
    }

    private void resizeCanvas() {
        canvas.setWidth(Math.max(1, getWidth() - 2));
        canvas.setHeight(Math.max(1, getHeight() - 2));
        canvas.relocate(1, 1);
        quiet = false;
        draw();
    }

    private void frame() {
        if (mode == Mode.OFF) return;
        float[] db = clock.spectrum(0, BANDS);
        boolean anything = false;
        for (int i = 0; i < BANDS; i++) {
            // a gentle tilt lifts the highs, which carry far less energy than the lows in music
            double tilted = db[i] + 14.0 * i / BANDS;
            double target = Math.max(0, Math.min(1, (tilted - FLOOR_DB) / (CEILING_DB - FLOOR_DB)));
            level[i] = target > level[i] ? target : Math.max(target, level[i] - FALL_PER_FRAME);
            peak[i] = level[i] >= peak[i] ? level[i] : Math.max(level[i], peak[i] - PEAK_FALL);
            if (peak[i] > 0.002) anything = true;
        }
        if (!anything && quiet) return;  // silent and already drawn that way
        quiet = !anything;
        draw();
    }

    private void draw() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        if (mode == Mode.OFF || w < 8 || h < 8) return;
        double pad = 5, plotW = w - pad * 2, plotH = h - pad * 2, base = h - pad;
        if (mode == Mode.BARS) {
            double slot = plotW / BANDS, barW = Math.max(1.5, slot - 1.5);
            g.setFill(new LinearGradient(0, base, 0, pad, false, CycleMethod.NO_CYCLE, new Stop(0, Theme.ACCENT.deriveColor(0, 1, 0.75, 1)),
                    new Stop(0.6, Theme.ACCENT), new Stop(1, Theme.CYAN)));
            for (int i = 0; i < BANDS; i++) {
                double barH = Math.max(1.5, level[i] * plotH);
                g.fillRect(pad + i * slot, base - barH, barW, barH);
            }
            g.setFill(Theme.TEXT);
            for (int i = 0; i < BANDS; i++) {
                if (peak[i] > 0.02) g.fillRect(pad + i * slot, base - peak[i] * plotH - 1.5, barW, 1.5);
            }
        } else {
            double[] xs = new double[BANDS + 2], ys = new double[BANDS + 2];
            for (int i = 0; i < BANDS; i++) {
                xs[i] = pad + plotW * i / (BANDS - 1);
                ys[i] = base - Math.max(1, level[i] * plotH);
            }
            xs[BANDS] = pad + plotW;
            ys[BANDS] = base;
            xs[BANDS + 1] = pad;
            ys[BANDS + 1] = base;
            Color top = Theme.CYAN;
            g.setFill(new LinearGradient(0, pad, 0, base, false, CycleMethod.NO_CYCLE, new Stop(0, top.deriveColor(0, 1, 1, 0.45)),
                    new Stop(1, Theme.ACCENT.deriveColor(0, 1, 1, 0.05))));
            g.fillPolygon(xs, ys, BANDS + 2);
            g.setStroke(top);
            g.setLineWidth(1.6);
            g.strokePolyline(xs, ys, BANDS);
        }
    }
}
