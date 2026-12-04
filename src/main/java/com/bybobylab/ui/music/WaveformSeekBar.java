package com.bybobylab.ui.music;

import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.util.function.DoubleConsumer;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * Seek bar that shows the waveform overview of the current track: the played part lit, the rest dim, a
 * playhead, and the time under the mouse. Click or drag to seek. Without an overview (still being computed,
 * or the file cannot be decoded) it falls back to a plain progress line.
 */
final class WaveformSeekBar extends Region {
    private static final Color UNPLAYED = Color.web("#3b4656"), PLAYED_TOP = Theme.CYAN, PLAYED_BOTTOM = Theme.ACCENT;

    private final Canvas canvas = new Canvas();
    private float[] peaks = new float[0];
    private double position, duration;
    private double hoverX = -1;
    private boolean dragging;
    private double drawnPlayX = -1;
    private DoubleConsumer onSeek = seconds -> { };

    WaveformSeekBar() {
        getStyleClass().add("waveform-seek");
        getChildren().add(canvas);
        setMinHeight(34);
        setPrefHeight(44);
        setMinWidth(80);
        setCursor(Cursor.HAND);
        widthProperty().addListener((o, a, b) -> resizeCanvas());
        heightProperty().addListener((o, a, b) -> resizeCanvas());
        setOnMouseMoved(e -> hover(e.getX()));
        setOnMouseExited(e -> {
            if (!dragging) hover(-1);
        });
        setOnMousePressed(e -> {
            if (duration <= 0) return;
            dragging = true;
            hover(e.getX());
        });
        setOnMouseDragged(e -> {
            if (dragging) hover(Math.max(0, Math.min(getWidth(), e.getX())));
        });
        setOnMouseReleased(e -> {
            if (!dragging) return;
            dragging = false;
            double x = Math.max(0, Math.min(getWidth(), e.getX()));
            onSeek.accept(duration * x / Math.max(1, getWidth()));
            hover(contains(e.getX(), e.getY()) ? x : -1);
        });
    }

    /** Called with the target position in seconds when the user releases the mouse. */
    void setOnSeek(DoubleConsumer handler) { onSeek = handler; }

    /** Sets the overview: (min, max) pairs in -1..1; an empty array shows the plain progress line. */
    void setPeaks(float[] minMaxPairs) {
        peaks = minMaxPairs == null ? new float[0] : minMaxPairs;
        draw();
    }

    /** Updates the playhead. Cheap when nothing visible changes, so it can be called every frame. */
    void setProgress(double positionSeconds, double durationSeconds) {
        boolean durationChanged = durationSeconds != duration;
        position = positionSeconds;
        duration = durationSeconds;
        double playX = playX();
        if (durationChanged || Math.abs(playX - drawnPlayX) >= 0.5) draw();
    }

    private double playX() { return duration > 0 ? Math.max(0, Math.min(1, position / duration)) * canvas.getWidth() : 0; }

    private void hover(double x) {
        if (x == hoverX) return;
        hoverX = x;
        draw();
    }

    private void resizeCanvas() {
        canvas.setWidth(Math.max(1, getWidth()));
        canvas.setHeight(Math.max(1, getHeight()));
        draw();
    }

    private void draw() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        double playX = dragging && hoverX >= 0 ? hoverX : playX();
        drawnPlayX = playX();
        double mid = Math.floor(h / 2) + 0.5;
        int buckets = peaks.length / 2;
        if (buckets > 0) {
            // one bar every three pixels, each showing the loudest part of the audio it covers
            double barStep = 3, barWidth = 2;
            int bars = (int) (w / barStep);
            for (int i = 0; i < bars; i++) {
                int from = (int) ((long) i * buckets / bars), to = Math.max(from + 1, (int) ((long) (i + 1) * buckets / bars));
                float peak = 0;
                for (int b = from; b < to && b < buckets; b++) peak = Math.max(peak, Math.max(Math.abs(peaks[b * 2]), Math.abs(peaks[b * 2 + 1])));
                double half = Math.max(1, Math.min(1, Math.pow(peak, 0.8)) * (h / 2 - 2));
                double x = i * barStep;
                g.setFill(x + barWidth <= playX ? PLAYED_BOTTOM.interpolate(PLAYED_TOP, half / (h / 2)) : UNPLAYED);
                g.fillRect(x, mid - half, barWidth, half * 2);
            }
        } else {
            g.setFill(Theme.BG3);
            g.fillRoundRect(0, mid - 2.5, w, 5, 5, 5);
            if (duration > 0) {
                g.setFill(PLAYED_BOTTOM);
                g.fillRoundRect(0, mid - 2.5, playX, 5, 5, 5);
            }
        }
        if (duration > 0) {
            g.setFill(Theme.TEXT);
            g.fillRect(Math.round(playX) - 1, 1, 2, h - 2);
        }
        if (hoverX >= 0 && duration > 0) {
            double x = Math.round(hoverX) + 0.5;
            g.setStroke(Theme.TEXT_DIM);
            g.setLineWidth(1);
            g.strokeLine(x, 0, x, h);
            String label = Fx.time(duration * hoverX / Math.max(1, w));
            g.setFont(Font.font(Theme.FONT_MONO, 10.5));
            boolean rightSide = hoverX < w - 44;
            double labelX = rightSide ? x + 4 : x - 40;
            g.setFill(Color.color(0.02, 0.03, 0.04, 0.88));
            g.fillRoundRect(labelX, 1, 36, 14, 4, 4);
            g.setFill(Theme.TEXT);
            g.setTextAlign(TextAlignment.CENTER);
            g.fillText(label, labelX + 18, 12);
        }
    }
}
