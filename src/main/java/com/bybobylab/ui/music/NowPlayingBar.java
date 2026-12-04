package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.playback.RepeatMode;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.Optional;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The strip at the bottom of the MUSIC workspace: cover, title and artist of the current track, favourite,
 * shuffle and repeat, the music volume, the waveform seek bar with position and length, and the spectrum
 * visualizer. (Play / pause / skip live in the application's transport bar right below it.)
 */
final class NowPlayingBar extends HBox {
    private final MusicUi ui;
    private final ArtworkView cover;
    private final Label title = new Label("Nothing is playing"), artist = new Label("Double-click a track to start");
    private final Label position = Controls.readout("0:00"), length = Controls.readout("0:00");
    private final WaveformSeekBar seekBar = new WaveformSeekBar();
    private final SpectrumView spectrum;
    private final ToggleButton favorite = Controls.iconToggle(Icons.HEART_OUTLINE, "Favourite (Alt+L)");
    private final ToggleButton shuffle = Controls.iconToggle(Icons.SHUFFLE, "Shuffle (Alt+S)");
    private final ToggleButton repeat = Controls.iconToggle(Icons.REPEAT, "Repeat");
    private final Label repeatOne = new Label("1");
    private final Button mute = Controls.iconButton(Icons.VOLUME, "Mute / unmute the music");
    private final Slider volume = new Slider(0, 1, 0.8);
    private Track current;
    private boolean updating;
    private double volumeBeforeMute = 0.8;
    private SpectrumView.Mode spectrumMode;

    /** @param openMiniPlayer what the mini-player button does */
    NowPlayingBar(MusicUi ui, Runnable openMiniPlayer) {
        this.ui = ui;
        getStyleClass().add("now-playing");
        setAlignment(Pos.CENTER_LEFT);

        cover = new ArtworkView(ui.artwork, 76);
        title.getStyleClass().add("now-title");
        artist.getStyleClass().add("now-artist");
        title.setMinWidth(0);
        artist.setMinWidth(0);
        VBox names = new VBox(1, title, artist);
        names.setAlignment(Pos.CENTER_LEFT);
        names.setMinWidth(60);
        HBox.setHgrow(names, Priority.ALWAYS);

        favorite.getStyleClass().add("heart-toggle");
        favorite.setOnAction(e -> {
            if (current != null) ui.actions.setFavorite(java.util.List.of(current), favorite.isSelected());
            else favorite.setSelected(false);
        });
        shuffle.setOnAction(e -> ui.playback.setShuffle(shuffle.isSelected()));
        repeatOne.getStyleClass().add("repeat-badge");
        repeatOne.setMouseTransparent(true);
        StackPane repeatGraphic = new StackPane(Icons.of(Icons.REPEAT, 16), repeatOne);
        StackPane.setAlignment(repeatOne, Pos.BOTTOM_RIGHT);
        repeat.setGraphic(repeatGraphic);
        repeat.setOnAction(e -> ui.playback.setRepeat(ui.playback.repeat().next()));

        volume.getStyleClass().add("volume-slider");
        volume.setPrefWidth(104);
        volume.setMinWidth(70);
        volume.setFocusTraversable(false);
        volume.valueProperty().addListener((o, was, v) -> {
            if (!updating) ui.playback.setVolume(v.doubleValue());
        });
        mute.setOnAction(e -> {
            if (ui.playback.volume() > 0.001) {
                volumeBeforeMute = ui.playback.volume();
                ui.playback.setVolume(0);
            } else {
                ui.playback.setVolume(volumeBeforeMute > 0.02 ? volumeBeforeMute : 0.8);
            }
        });
        Button mini = Controls.iconButton(Icons.MINI, "Mini-player (Ctrl+M)");
        mini.setOnAction(e -> openMiniPlayer.run());

        HBox controls = new HBox(2, favorite, shuffle, repeat, Controls.gap(8), mute, volume, Controls.gap(4), mini);
        controls.setAlignment(Pos.CENTER_RIGHT);
        HBox top = new HBox(10, names, controls);
        top.setAlignment(Pos.CENTER_LEFT);

        position.setMinWidth(44);
        position.setAlignment(Pos.CENTER_RIGHT);
        length.setMinWidth(44);
        length.getStyleClass().add("faint");
        HBox.setHgrow(seekBar, Priority.ALWAYS);
        HBox bottom = new HBox(8, position, seekBar, length);
        bottom.setAlignment(Pos.CENTER);
        seekBar.setOnSeek(ui.playback::seek);

        VBox center = new VBox(6, top, bottom);
        center.setAlignment(Pos.CENTER_LEFT);
        center.setMinWidth(0);
        HBox.setHgrow(center, Priority.ALWAYS);

        spectrum = new SpectrumView(ui.clock);
        spectrum.setMinSize(150, 76);
        spectrum.setPrefSize(196, 76);
        spectrum.setMaxSize(196, 76);
        Tooltip.install(spectrum, new Tooltip("Spectrum of the music after the equalizer. Change or switch it off in Settings > Interface."));

        getChildren().addAll(cover, center, spectrum);
        widthProperty().addListener((o, was, w) -> layoutSpectrum());
        applyVisualizerSetting();

        ui.clock.whileShowing(this, this::frame);
        trackChanged();
        stateChanged();
    }

    /** The {@code ui.visualizer} setting changed. */
    void applyVisualizerSetting() {
        spectrumMode = SpectrumView.Mode.fromSetting(ui.settings.getString(SettingKeys.UI_VISUALIZER, "bars"));
        spectrum.setMode(spectrumMode);
        layoutSpectrum();
    }

    private void layoutSpectrum() { Fx.setShown(spectrum, spectrumMode != SpectrumView.Mode.OFF && getWidth() >= 720); }

    /** The current track (or its data) changed: titles, cover, favourite, waveform. */
    void trackChanged() {
        Optional<Track> now = ui.playback.current();
        Track before = current;
        current = now.orElse(null);
        if (current == null) {
            title.setText("Nothing is playing");
            artist.setText("Double-click a track to start");
            cover.show("");
            seekBar.setPeaks(new float[0]);
            favorite.setSelected(false);
            setFavoriteIcon(false);
            return;
        }
        title.setText(current.title());
        artist.setText(current.displayArtist() + (current.album().isBlank() ? "" : "  —  " + current.album()));
        cover.show(current.artworkKey());
        favorite.setSelected(current.favorite());
        setFavoriteIcon(current.favorite());
        if (before == null || !before.path().equals(current.path())) {
            seekBar.setPeaks(new float[0]);
            Track wanted = current;
            Fx.then(ui.waveforms.peaks(wanted.path()), peaks -> {
                if (current != null && current.path().equals(wanted.path())) seekBar.setPeaks(peaks);
            });
        }
    }

    /** Shuffle, repeat or volume changed. */
    void stateChanged() {
        updating = true;
        shuffle.setSelected(ui.playback.shuffle());
        RepeatMode mode = ui.playback.repeat();
        repeat.setSelected(mode != RepeatMode.OFF);
        repeatOne.setVisible(mode == RepeatMode.ONE);
        repeat.getTooltip().setText(switch (mode) {
            case OFF -> "Repeat: off (Alt+R)";
            case ALL -> "Repeat: the whole queue (Alt+R)";
            case ONE -> "Repeat: this track (Alt+R)";
        });
        double v = ui.playback.volume();
        if (!volume.isValueChanging()) volume.setValue(v);
        mute.getGraphic().setOpacity(v <= 0.001 ? 0.35 : 1.0);
        updating = false;
    }

    private void setFavoriteIcon(boolean on) {
        favorite.setGraphic(Icons.of(on ? Icons.HEART : Icons.HEART_OUTLINE, 16));
    }

    private void frame() {
        double seconds = ui.playback.position(), total = ui.playback.duration();
        position.setText(Fx.time(seconds));
        length.setText(total > 0 ? Fx.time(total) : "-:--");
        seekBar.setProgress(seconds, total);
    }
}
