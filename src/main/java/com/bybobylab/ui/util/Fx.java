package com.bybobylab.ui.util;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.util.Duration;

/** JavaFX threading and formatting helpers. */
public final class Fx {
    private Fx() {}

    /** Runs now if already on the JavaFX thread, otherwise schedules it there. */
    public static void run(Runnable r) {
        if (Platform.isFxApplicationThread()) r.run();
        else Platform.runLater(r);
    }

    /** Wraps a consumer so that it always executes on the JavaFX thread (for event-bus subscriptions). */
    public static <T> Consumer<T> onFx(Consumer<T> consumer) { return value -> run(() -> consumer.accept(value)); }

    /** Delivers the outcome of a background future on the JavaFX thread. */
    public static <T> void then(CompletableFuture<T> future, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        future.whenComplete((BiConsumer<T, Throwable>) (value, error) -> run(() -> {
            if (error != null) {
                if (onError != null) onError.accept(error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error);
            } else if (onSuccess != null) {
                onSuccess.accept(value);
            }
        }));
    }

    public static <T> void then(CompletableFuture<T> future, Consumer<T> onSuccess) { then(future, onSuccess, null); }

    /** Shows / hides a node and removes it from layout while hidden. */
    public static void setShown(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    /** Collapses bursts of calls: the action runs once, {@code millis} after the last request. JavaFX thread only. */
    public static final class Debouncer {
        private final PauseTransition timer;
        private Runnable pending;

        public Debouncer(double millis) {
            timer = new PauseTransition(Duration.millis(millis));
            timer.setOnFinished(e -> {
                Runnable r = pending;
                pending = null;
                if (r != null) r.run();
            });
        }

        public void request(Runnable action) {
            pending = action;
            timer.playFromStart();
        }

        public void cancel() {
            pending = null;
            timer.stop();
        }
    }

    // ------------------------------------------------------------------ formatting
    /** 75 -> "1:15", 3725 -> "1:02:05". */
    public static String time(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) seconds = 0;
        long s = (long) Math.floor(seconds);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    /** Timeline style with milliseconds: "1:15.250". */
    public static String timeMillis(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) seconds = 0;
        long ms = Math.round(seconds * 1000.0);
        return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60000, (ms / 1000) % 60, ms % 1000);
    }

    public static String db(double db) {
        if (db <= -79.5) return "-∞ dB";
        return String.format(Locale.ROOT, "%+.1f dB", db);
    }

    public static String number(double value, int decimals) { return String.format(Locale.ROOT, "%." + decimals + "f", value); }

    /** Fader position (0..1) to dB: 0 = silence, 0.75 = 0 dB, 1 = +6 dB. */
    public static double faderToDb(double position) {
        if (position <= 0.001) return -80.0;
        if (position >= 0.75) return (position - 0.75) / 0.25 * 6.0;
        // smooth taper: -60 dB near the bottom rising to 0 dB at three quarters
        double t = position / 0.75;
        return 60.0 * (Math.pow(t, 0.4) - 1.0);
    }

    public static double dbToFader(double db) {
        if (db <= -79.5) return 0.0;
        if (db >= 0.0) return Math.min(1.0, 0.75 + db / 6.0 * 0.25);
        double t = Math.pow(Math.max(0.0, db / 60.0 + 1.0), 1.0 / 0.4);
        return t * 0.75;
    }
}
