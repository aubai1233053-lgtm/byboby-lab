package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

/**
 * The mini-player: a compact, always-on-top window with cover, title, transport, seek and volume. While it
 * is open the main window is hidden; closing it (its button, Esc, Ctrl+M or Alt+F4) brings the main window
 * back. It can be dragged anywhere and remembers its place.
 */
final class MiniPlayer {
    private static final String POSITION_KEY = "music.miniPlayer.position";
    private static final double WIDTH = 452, HEIGHT = 118;

    private final MusicUi ui;
    private final Stage stage = new Stage(StageStyle.UNDECORATED);
    private final ArtworkView cover;
    private final Label title = new Label(), artist = new Label();
    private final Label position = Controls.readout("0:00"), length = Controls.readout("0:00");
    private final Slider seek = new Slider(0, 1, 0);
    private final Slider volume = new Slider(0, 1, 0.8);
    private final Button play = Controls.iconButton(Icons.PLAY, "Play / pause (Space)", 18);
    private boolean seeking, updating, shownPlaying;
    private double dragOffsetX, dragOffsetY;

    MiniPlayer(MusicUi ui) {
        this.ui = ui;
        cover = new ArtworkView(ui.artwork, 90);
        title.getStyleClass().add("now-title");
        artist.getStyleClass().add("now-artist");
        title.setMinWidth(0);
        artist.setMinWidth(0);

        Button restore = Controls.iconButton(Icons.MINI, "Back to the main window (Ctrl+M)", 13);
        restore.setOnAction(e -> close());
        VBox names = new VBox(0, title, artist);
        names.setMinWidth(0);
        HBox.setHgrow(names, Priority.ALWAYS);
        HBox top = new HBox(6, names, restore);
        top.setAlignment(Pos.TOP_LEFT);

        seek.getStyleClass().add("seek-slider");
        seek.setFocusTraversable(false);
        seek.setOnMousePressed(e -> seeking = true);
        seek.setOnMouseReleased(e -> {
            ui.playback.seek(seek.getValue());
            seeking = false;
        });
        HBox.setHgrow(seek, Priority.ALWAYS);
        position.setMinWidth(38);
        length.setMinWidth(38);
        HBox seekRow = new HBox(6, position, seek, length);
        seekRow.setAlignment(Pos.CENTER);

        Button previous = Controls.iconButton(Icons.PREVIOUS, "Previous", 15), next = Controls.iconButton(Icons.NEXT, "Next", 15);
        previous.setOnAction(e -> ui.playback.previous());
        next.setOnAction(e -> ui.playback.next());
        play.getStyleClass().add("mini-play");
        play.setOnAction(e -> ui.playback.togglePlayPause());
        volume.getStyleClass().add("volume-slider");
        volume.setPrefWidth(96);
        volume.setFocusTraversable(false);
        volume.valueProperty().addListener((o, was, v) -> {
            if (!updating) ui.playback.setVolume(v.doubleValue());
        });
        HBox transport = new HBox(4, previous, play, next, Controls.spacer(), Icons.of(Icons.VOLUME, 14), volume);
        transport.setAlignment(Pos.CENTER_LEFT);

        VBox right = new VBox(4, top, seekRow, transport);
        right.setAlignment(Pos.CENTER_LEFT);
        right.setMinWidth(0);
        HBox.setHgrow(right, Priority.ALWAYS);
        HBox root = new HBox(12, cover, right);
        root.getStyleClass().add("mini-player");
        root.setAlignment(Pos.CENTER_LEFT);

        // the whole surface is a drag handle (the controls consume their own mouse events)
        root.setOnMousePressed(e -> {
            dragOffsetX = e.getScreenX() - stage.getX();
            dragOffsetY = e.getScreenY() - stage.getY();
        });
        root.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragOffsetX);
            stage.setY(e.getScreenY() - dragOffsetY);
        });

        Scene scene = new Scene(root, WIDTH, HEIGHT);
        Theme.apply(scene, ui.settings.getString(SettingKeys.THEME, "dark"));
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.SPACE) ui.playback.togglePlayPause();
            else if (e.getCode() == KeyCode.ESCAPE || (e.getCode() == KeyCode.M && e.isControlDown())) close();
            else if (e.getCode() == KeyCode.RIGHT && e.isControlDown()) ui.playback.next();
            else if (e.getCode() == KeyCode.LEFT && e.isControlDown()) ui.playback.previous();
        });
        stage.setScene(scene);
        stage.setTitle("Byboby-lab mini-player");
        stage.setAlwaysOnTop(true);
        stage.setResizable(false);
        stage.setFullScreenExitKeyCombination(KeyCombination.NO_MATCH);
        stage.setOnCloseRequest(e -> {  // Alt+F4 on the mini-player means "back to the main window", not "quit"
            e.consume();
            close();
        });

        ui.clock.whileShowing(root, this::frame);
    }

    boolean isShowing() { return stage.isShowing(); }

    /** Opens the mini-player (hiding the main window) or closes it (showing the main window again). */
    void toggle() {
        if (stage.isShowing()) close();
        else open();
    }

    private void open() {
        Window main = ui.shell.window();
        Theme.apply(stage.getScene(), ui.settings.getString(SettingKeys.THEME, "dark"));
        placeOnScreen(main);
        trackChanged();
        stateChanged();
        stage.show();
        if (main instanceof Stage mainStage) mainStage.hide();
    }

    private void close() {
        ui.settings.put(POSITION_KEY, Math.round(stage.getX()) + "," + Math.round(stage.getY()));
        // the main window comes back first: the application must never be without a showing window
        if (ui.shell.window() instanceof Stage mainStage) {
            mainStage.show();
            mainStage.toFront();
        }
        stage.hide();
    }

    /** At its remembered place when that is still on a screen, otherwise in the bottom-right corner of the main window's screen. */
    private void placeOnScreen(Window main) {
        String[] saved = ui.settings.getString(POSITION_KEY, "").split(",");
        if (saved.length == 2) {
            try {
                double x = Double.parseDouble(saved[0]), y = Double.parseDouble(saved[1]);
                if (!Screen.getScreensForRectangle(x, y, WIDTH, HEIGHT).isEmpty()) {
                    stage.setX(x);
                    stage.setY(y);
                    return;
                }
            } catch (NumberFormatException ignored) {
                // fall through to the default place
            }
        }
        Screen screen = main == null ? Screen.getPrimary()
                : Screen.getScreensForRectangle(main.getX(), main.getY(), Math.max(1, main.getWidth()), Math.max(1, main.getHeight())).stream().findFirst().orElse(Screen.getPrimary());
        Rectangle2D area = screen.getVisualBounds();
        stage.setX(area.getMaxX() - WIDTH - 24);
        stage.setY(area.getMaxY() - HEIGHT - 24);
    }

    /** The current track or its data changed. */
    void trackChanged() {
        Track t = ui.playback.current().orElse(null);
        title.setText(t == null ? "Nothing is playing" : t.title());
        artist.setText(t == null ? "" : t.displayArtist() + (t.album().isBlank() ? "" : "  —  " + t.album()));
        cover.show(t == null ? "" : t.artworkKey());
    }

    /** Volume or play state changed. */
    void stateChanged() {
        updating = true;
        if (!volume.isValueChanging()) volume.setValue(ui.playback.volume());
        updating = false;
        showPlaying(ui.playback.isPlaying());
    }

    private void showPlaying(boolean playing) {
        if (playing == shownPlaying && play.getGraphic() != null) return;
        shownPlaying = playing;
        play.setGraphic(Icons.of(playing ? Icons.PAUSE : Icons.PLAY, 18));
    }

    private void frame() {
        double seconds = ui.playback.position(), total = ui.playback.duration();
        position.setText(Fx.time(seconds));
        length.setText(total > 0 ? Fx.time(total) : "-:--");
        seek.setDisable(total <= 0);
        if (!seeking) {
            seek.setMax(total > 0 ? total : 1);
            seek.setValue(Math.min(seconds, seek.getMax()));
        }
        showPlaying(ui.playback.isPlaying());
    }
}
