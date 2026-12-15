package com.bybobylab.app;

import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.settings.SettingsWorkspace;
import com.bybobylab.ui.shell.MainWindow;
import com.bybobylab.ui.util.UiClock;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;

/** The JavaFX application: builds the context, the main window and wires start-up and shutdown. */
public final class BybobyLabApp extends Application {
    private static final Logger LOG = Logger.getLogger(BybobyLabApp.class.getName());

    private AppContext context;
    private UiClock clock;
    private Stage stage;

    @Override
    public void start(Stage primaryStage) {
        this.stage = primaryStage;
        String iconOut = getParameters().getNamed().get("write-icon");
        if (iconOut != null) {  // packaging helper: write the application icon and leave
            writeIco(brandIcon(256), Path.of(iconOut));
            Platform.exit();
            return;
        }
        try {
            String only = getParameters().getNamed().get("modules");
            context = AppContext.createDefault(only == null ? Modules.all() : Modules.named(only));
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Byboby-lab could not start", e);
            Dialogs.error(null, "Byboby-lab could not start", String.valueOf(e.getMessage()));
            Platform.exit();
            return;
        }
        configureFileLogging(context.paths());
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> LOG.log(Level.SEVERE, "Uncaught exception in " + thread.getName(), error));

        clock = new UiClock(context.engine(), context.devices(), context.events());
        context.register(UiClock.class, clock);
        SettingsWorkspace settingsWorkspace = new SettingsWorkspace(context);
        MainWindow window = new MainWindow(context, stage, clock, List.of(settingsWorkspace));
        settingsWorkspace.attach(window);
        context.register(MainWindow.class, window);

        Scene scene = window.createScene();
        stage.setScene(scene);
        stage.setTitle("Byboby-lab");
        stage.getIcons().addAll(brandIcon(32), brandIcon(64), brandIcon(256));
        restoreBounds();
        stage.show();
        // Windows applies the launcher's "show" hint to a program's first window: started from a minimised or hidden
        // console (a script, some shortcuts) Byboby-lab would come up minimised and look as if it had not started
        Platform.runLater(() -> {
            if (stage.isIconified()) stage.setIconified(false);
            stage.toFront();
        });

        String screenshots = getParameters().getNamed().get("screenshots");
        clock.start();
        if (screenshots == null) {
            context.devices().start();
            context.devices().restoreOnStartup();
        } else {
            takeScreenshots(window, scene, Path.of(screenshots));
        }
    }

    @Override
    public void stop() {
        if (context == null) return;
        saveBounds();
        if (clock != null) clock.stop();
        context.close();
    }

    // ------------------------------------------------------------------ window geometry
    private void restoreBounds() {
        // -Dbybobylab.window=1100x700 opens the window at exactly that size: for checking a layout at a given size
        String[] fixed = System.getProperty("bybobylab.window", "").split("x");
        if (fixed.length == 2) {
            try {
                stage.setWidth(Double.parseDouble(fixed[0]));
                stage.setHeight(Double.parseDouble(fixed[1]));
                stage.centerOnScreen();
                return;
            } catch (NumberFormatException ignored) {
                // fall through to the saved or the default size
            }
        }
        String saved = context.settings().getString(SettingKeys.UI_WINDOW_BOUNDS, "");
        String[] p = saved.split(",");
        if (p.length == 5) {
            try {
                double x = Double.parseDouble(p[0]), y = Double.parseDouble(p[1]), w = Double.parseDouble(p[2]), h = Double.parseDouble(p[3]);
                boolean onScreen = !javafx.stage.Screen.getScreensForRectangle(x, y, w, h).isEmpty();
                if (onScreen && w >= 800 && h >= 500) {
                    stage.setX(x);
                    stage.setY(y);
                    stage.setWidth(w);
                    stage.setHeight(h);
                }
                stage.setMaximized(Boolean.parseBoolean(p[4]));
                return;
            } catch (NumberFormatException ignored) {
                // fall through to the default size
            }
        }
        // first start: 1440 x 900, or what the screen has room for (a 1080p laptop at 125 % offers 1536 x 816)
        javafx.geometry.Rectangle2D room = javafx.stage.Screen.getPrimary().getVisualBounds();
        stage.setWidth(Math.min(1440, room.getWidth()));
        stage.setHeight(Math.min(900, room.getHeight()));
        stage.centerOnScreen();
    }

    private void saveBounds() {
        if (stage == null || stage.isIconified()) return;
        boolean max = stage.isMaximized();
        if (max) {  // remember the maximised flag but keep the previous normal geometry
            String[] p = context.settings().getString(SettingKeys.UI_WINDOW_BOUNDS, "").split(",");
            if (p.length == 5) {
                context.settings().put(SettingKeys.UI_WINDOW_BOUNDS, p[0] + "," + p[1] + "," + p[2] + "," + p[3] + ",true");
                return;
            }
        }
        context.settings().put(SettingKeys.UI_WINDOW_BOUNDS, stage.getX() + "," + stage.getY() + "," + stage.getWidth() + "," + stage.getHeight() + "," + max);
    }

    // ------------------------------------------------------------------ logging
    private static void configureFileLogging(AppPaths paths) {
        try {
            FileHandler handler = new FileHandler(paths.logs().resolve("bybobylab-%g.log").toString(), 2_000_000, 3, true);
            handler.setFormatter(new SimpleFormatter());
            handler.setLevel(Level.INFO);
            Logger.getLogger("").addHandler(handler);
        } catch (IOException | SecurityException e) {
            LOG.warning("File logging is unavailable: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ branding
    /** The Byboby-lab mark: a rotated square in the accent gradient on deep black. */
    static WritableImage brandIcon(int size) {
        Canvas canvas = new Canvas(size, size);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Theme.BG0);
        g.fillRoundRect(0, 0, size, size, size * 0.22, size * 0.22);
        double c = size / 2.0, r = size * 0.30;
        g.setFill(new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Theme.ACCENT), new Stop(1, Theme.CYAN)));
        g.fillPolygon(new double[] {c, c + r, c, c - r}, new double[] {c - r, c, c + r, c}, 4);
        g.setFill(Theme.BG0);
        double w = size * 0.035;
        for (int i = -1; i <= 1; i++) g.fillRect(c - r * 0.55, c + i * r * 0.34 - w, r * 1.1 * (1.0 - Math.abs(i) * 0.3), w * 2);
        SnapshotParameters params = new SnapshotParameters();
        params.setFill(Color.TRANSPARENT);
        return canvas.snapshot(params, null);
    }

    // ------------------------------------------------------------------ verification screenshots
    private void takeScreenshots(MainWindow window, Scene scene, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            LOG.warning("Cannot create " + dir);
            Platform.exit();
            return;
        }
        // one shot per workspace, plus one per additional state a workspace offers (tabs, sub-views)
        record Shot(Workspace workspace, String state) {}
        Deque<Shot> queue = new ArrayDeque<>();
        for (Workspace w : window.workspaces()) {
            queue.add(new Shot(w, ""));
            for (String state : w.screenshotStates()) queue.add(new Shot(w, state));
        }
        Runnable[] step = new Runnable[1];
        step[0] = () -> {
            Shot next = queue.poll();
            if (next == null) {
                // Leave the way a user does - close the window first, then let the toolkit shut down. Calling
                // Platform.exit() while the window is still showing intermittently crashes inside JavaFX's
                // native window code (glass.dll, WinWindow._close) during toolkit termination.
                for (javafx.stage.Window w : List.copyOf(javafx.stage.Window.getWindows())) w.hide();
                PauseTransition leave = new PauseTransition(Duration.millis(250));
                leave.setOnFinished(e -> Platform.exit());
                leave.play();
                return;
            }
            window.show(next.workspace().id());
            if (!next.state().isEmpty()) next.workspace().showScreenshotState(next.state());
            PauseTransition settle = new PauseTransition(Duration.millis(1100));
            settle.setOnFinished(e -> {
                clock.tick();
                String name = next.workspace().id() + (next.state().isEmpty() ? "" : "-" + next.state());
                writePng(scene.snapshot(null), dir.resolve(name + ".png"));
                step[0].run();
            });
            settle.play();
        };
        PauseTransition first = new PauseTransition(Duration.millis(600));
        first.setOnFinished(e -> step[0].run());
        first.play();
    }

    private static BufferedImage toBuffered(WritableImage image) {
        int w = (int) image.getWidth(), h = (int) image.getHeight();
        int[] pixels = new int[w * h];
        image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, w, h, pixels, 0, w);
        return out;
    }

    static void writePng(WritableImage image, Path file) {
        try {
            ImageIO.write(toBuffered(image), "png", file.toFile());
        } catch (IOException e) {
            LOG.warning("Could not write " + file + ": " + e.getMessage());
        }
    }

    /** Writes a Windows .ico file holding the image as a single PNG-compressed entry (up to 256 x 256). */
    static void writeIco(WritableImage image, Path file) {
        try {
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            ImageIO.write(toBuffered(image), "png", png);
            byte[] data = png.toByteArray();
            int w = (int) image.getWidth(), h = (int) image.getHeight();
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(22 + data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            b.putShort((short) 0).putShort((short) 1).putShort((short) 1);            // reserved, type = icon, one image
            b.put((byte) (w >= 256 ? 0 : w)).put((byte) (h >= 256 ? 0 : h)).put((byte) 0).put((byte) 0);
            b.putShort((short) 1).putShort((short) 32).putInt(data.length).putInt(22);  // planes, bits per pixel, size, offset
            b.put(data);
            if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
            Files.write(file, b.array());
        } catch (IOException e) {
            LOG.warning("Could not write " + file + ": " + e.getMessage());
        }
    }
}
