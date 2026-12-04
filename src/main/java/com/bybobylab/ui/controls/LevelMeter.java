package com.bybobylab.ui.controls;

import com.bybobylab.audio.Meters;
import javafx.geometry.Orientation;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

/**
 * Peak level meter with studio ballistics: instant attack, steady fall-back, a peak-hold marker and a
 * latching clip indicator. Feed it once per frame from {@link com.bybobylab.ui.util.UiClock} with
 * {@link #update(double)} (linear peak, 1.0 = full scale). Scale: -60 dBFS to +3 dBFS.
 */
public final class LevelMeter extends Region {
    private static final double MIN_DB = -60.0, MAX_DB = 3.0;
    private static final double FALL_PER_FRAME = 1.3;  // about 40 dB per second at 30 fps

    private final Canvas canvas = new Canvas();
    private final Orientation orientation;
    private double shownDb = -120.0, holdDb = -120.0;
    private int holdFrames, clipFrames;
    private boolean dirty = true;

    public LevelMeter(Orientation orientation) {
        this.orientation = orientation;
        getStyleClass().add("level-meter");
        getChildren().add(canvas);
        if (orientation == Orientation.VERTICAL) {
            setMinSize(6, 40);
            setPrefSize(9, 140);
        } else {
            setMinSize(40, 5);
            setPrefSize(160, 8);
        }
        widthProperty().addListener((o, a, b) -> resizeCanvas());
        heightProperty().addListener((o, a, b) -> resizeCanvas());
        setOnMouseClicked(e -> {  // click clears the clip latch and the peak hold
            clipFrames = 0;
            holdDb = -120.0;
            dirty = true;
            draw();
        });
    }

    /** Advances the ballistics by one frame and repaints if something moved. */
    public void update(double linearPeak) {
        double db = Meters.toDb(linearPeak);
        double before = shownDb, holdBefore = holdDb;
        int clipBefore = clipFrames;
        shownDb = db > shownDb ? db : Math.max(db, shownDb - FALL_PER_FRAME);
        if (db >= holdDb) {
            holdDb = db;
            holdFrames = 40;
        } else if (holdFrames > 0) {
            holdFrames--;
        } else {
            holdDb = Math.max(-120.0, holdDb - 0.9);
        }
        if (linearPeak >= 0.999) clipFrames = 75;
        else if (clipFrames > 0) clipFrames--;
        if (dirty || Math.abs(before - shownDb) > 0.05 || Math.abs(holdBefore - holdDb) > 0.05 || (clipBefore > 0) != (clipFrames > 0)) draw();
    }

    /** Latches the clip indicator (for clip flags reported separately by the engine). */
    public void flagClip() {
        if (clipFrames == 0) dirty = true;
        clipFrames = 75;
    }

    /** Highest recent level in dBFS (the peak-hold marker). */
    public double peakHoldDb() { return holdDb; }

    public boolean clipped() { return clipFrames > 0; }

    private void resizeCanvas() {
        canvas.setWidth(Math.max(1, getWidth()));
        canvas.setHeight(Math.max(1, getHeight()));
        dirty = true;
        draw();
    }

    private static double fraction(double db) { return Math.max(0.0, Math.min(1.0, (db - MIN_DB) / (MAX_DB - MIN_DB))); }

    private void draw() {
        dirty = false;
        double w = canvas.getWidth(), h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Theme.BG0);
        g.fillRect(0, 0, w, h);
        boolean vertical = orientation == Orientation.VERTICAL;
        double clipSize = vertical ? Math.min(6, h * 0.08) : Math.min(6, w * 0.06);
        double length = (vertical ? h : w) - clipSize - 1;
        double level = fraction(shownDb) * length, hold = fraction(holdDb) * length;
        // colours run from cyan at the bottom through green and amber to red at 0 dBFS
        Stop[] stops = {new Stop(0.0, Color.web("#1b6fb5")), new Stop(fraction(-24), Theme.ACCENT), new Stop(fraction(-12), Theme.OK),
                new Stop(fraction(-5), Theme.WARN), new Stop(fraction(-0.5), Theme.DANGER), new Stop(1.0, Theme.DANGER)};
        if (vertical) {
            g.setFill(new LinearGradient(0, h, 0, clipSize + 1, false, CycleMethod.NO_CYCLE, stops));
            g.fillRect(0, h - level, w, level);
            g.setFill(Theme.BG0);
            for (double y = h - 3; y > clipSize; y -= 3) g.fillRect(0, y, w, 1);  // LED segmentation
            if (holdDb > MIN_DB) {
                g.setFill(Theme.TEXT);
                g.fillRect(0, h - hold - 1, w, 1.5);
            }
            g.setFill(clipFrames > 0 ? Theme.DANGER : Theme.LINE_SOFT);
            g.fillRect(0, 0, w, clipSize);
        } else {
            g.setFill(new LinearGradient(0, 0, length, 0, false, CycleMethod.NO_CYCLE, stops));
            g.fillRect(0, 0, level, h);
            g.setFill(Theme.BG0);
            for (double x = 3; x < length; x += 3) g.fillRect(x, 0, 1, h);
            if (holdDb > MIN_DB) {
                g.setFill(Theme.TEXT);
                g.fillRect(hold - 1, 0, 1.5, h);
            }
            g.setFill(clipFrames > 0 ? Theme.DANGER : Theme.LINE_SOFT);
            g.fillRect(w - clipSize, 0, clipSize, h);
        }
    }
}
