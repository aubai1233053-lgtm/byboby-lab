package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The right-hand inspector of the MUSIC workspace: details of the selected track - or, while nothing is
 * selected, of the track that is playing: cover, tags, file information, play count and the favourite switch.
 * A selection of several tracks shows a summary with the actions that apply to all of them.
 */
final class TrackInspector extends VBox {
    private final MusicUi ui;
    private List<Track> selection = List.of();
    private long sizeRequestedFor = -1;
    private String fileSizeText = "";

    TrackInspector(MusicUi ui) {
        super(10);
        this.ui = ui;
        getStyleClass().add("track-inspector");
        refresh();
    }

    /** The selection of the active page changed (an empty list means: show the playing track). */
    void select(List<Track> tracks) {
        selection = List.copyOf(tracks);
        refresh();
    }

    /** Rebuilds the panel from the library's current data (after edits, favourites, plays, track changes). */
    void refresh() {
        // the selection holds snapshots: show the library's current version of each track, drop removed ones
        List<Track> fresh = selection.stream().map(t -> ui.library.track(t.id()).orElse(null)).filter(t -> t != null).toList();
        if (fresh.size() > 1) {
            showMany(fresh);
        } else if (fresh.size() == 1) {
            showOne(fresh.get(0), "Selected track");
        } else {
            Track playing = ui.playback.current().orElse(null);
            if (playing != null) showOne(playing, ui.playback.isPlaying() ? "Now playing" : "Current track");
            else showNothing();
        }
    }

    private void showNothing() {
        ArtworkView cover = new ArtworkView(ui.artwork, 238);
        Label hint = Controls.caption("Select a track to see its details here.\n\nDrop audio files or folders anywhere on the library to import them.");
        getChildren().setAll(Controls.heading("Track"), cover, hint);
    }

    private void showMany(List<Track> tracks) {
        double seconds = tracks.stream().mapToDouble(Track::durationSeconds).sum();
        Label count = new Label(tracks.size() + " tracks selected");
        count.getStyleClass().add("inspector-title");
        Label total = Controls.caption("Total time " + MusicUi.longDuration(seconds));
        Button play = Controls.primaryButton("Play", Icons.PLAY);
        play.setOnAction(e -> ui.actions.play(tracks, 0));
        Button next = Controls.button("Play next", Icons.NEXT);
        next.setOnAction(e -> ui.actions.playNext(tracks));
        Button queue = Controls.button("Add to queue", Icons.QUEUE);
        queue.setOnAction(e -> ui.actions.addToQueue(tracks));
        Button favorite = Controls.button("Add to favourites", Icons.HEART);
        favorite.setOnAction(e -> ui.actions.setFavorite(tracks, true));
        Button edit = Controls.button("Edit tags...", Icons.EDIT);
        edit.setOnAction(e -> ui.actions.editTags(tracks));
        VBox buttons = new VBox(6, play, next, queue, favorite, edit);
        for (Node b : buttons.getChildren()) ((Button) b).setMaxWidth(Double.MAX_VALUE);
        ArtworkView cover = new ArtworkView(ui.artwork, 238);
        cover.show(tracks.stream().map(Track::artworkKey).filter(k -> !k.isEmpty()).findFirst().orElse(""));
        getChildren().setAll(Controls.heading("Selection"), cover, count, total, buttons);
    }

    private void showOne(Track t, String heading) {
        ArtworkView cover = new ArtworkView(ui.artwork, 238);
        cover.show(t.artworkKey());
        Label title = new Label(t.title());
        title.getStyleClass().add("inspector-title");
        title.setWrapText(true);
        Label artist = new Label(t.displayArtist());
        artist.getStyleClass().add("inspector-artist");
        artist.setWrapText(true);
        Label album = Controls.caption(t.displayAlbum() + (t.year() > 0 ? "  ·  " + t.year() : ""));

        Button favorite = Controls.button(t.favorite() ? "Favourite" : "Add to favourites", t.favorite() ? Icons.HEART : Icons.HEART_OUTLINE);
        favorite.getStyleClass().add("favorite-toggle");
        if (t.favorite()) favorite.getStyleClass().add("on");
        favorite.setOnAction(e -> ui.actions.toggleFavorite(t));
        Button edit = Controls.iconButton(Icons.EDIT, "Edit tags...");
        edit.setOnAction(e -> ui.actions.editTags(List.of(t)));
        Button folder = Controls.iconButton(Icons.FOLDER_OPEN, "Show in Explorer");
        folder.setOnAction(e -> ui.actions.showInExplorer(t));
        HBox.setHgrow(favorite, Priority.ALWAYS);
        favorite.setMaxWidth(Double.MAX_VALUE);
        HBox actions = new HBox(6, favorite, edit, folder);
        actions.setAlignment(Pos.CENTER_LEFT);

        HBox chips = new HBox(6);
        chips.getChildren().add(Controls.chip(extension(t).toUpperCase(Locale.ROOT), "accent"));
        if (!t.genre().isBlank()) chips.getChildren().add(Controls.chip(t.genre(), null));
        if (t.missing()) chips.getChildren().add(Controls.chip("FILE MISSING", "danger"));

        GridPane details = new GridPane();
        details.getStyleClass().add("inspector-details");
        details.setHgap(10);
        details.setVgap(5);
        ColumnConstraints names = new ColumnConstraints();
        names.setMinWidth(78);
        ColumnConstraints values = new ColumnConstraints();
        values.setHgrow(Priority.ALWAYS);
        details.getColumnConstraints().addAll(names, values);
        int row = 0;
        row = detail(details, row, "Album artist", t.albumArtist());
        row = detail(details, row, "Track", t.trackNumber() > 0 ? Integer.toString(t.trackNumber()) : "");
        row = detail(details, row, "Length", Fx.time(t.durationSeconds()));
        row = detail(details, row, "Plays", Integer.toString(t.playCount()));
        row = detail(details, row, "Last played", t.playCount() > 0 ? MusicUi.date(t.lastPlayedAt()) : "never");
        row = detail(details, row, "Added", MusicUi.date(t.addedAt()));
        Label size = value(sizeRequestedFor == t.id() ? fileSizeText : "");
        details.addRow(row++, name("File size"), size);
        Label location = value(t.path().toString());
        location.getStyleClass().add("inspector-path");
        details.addRow(row, name("Location"), location);

        getChildren().setAll(Controls.heading(heading), cover, title, artist, album, chips, actions, details);

        if (sizeRequestedFor != t.id()) {  // the file size is read off the JavaFX thread, once per track
            sizeRequestedFor = t.id();
            fileSizeText = "";
            ui.background(() -> Files.isRegularFile(t.path()) ? MusicUi.fileSize(Files.size(t.path())) : "file not found", text -> {
                if (sizeRequestedFor != t.id()) return;
                fileSizeText = text;
                size.setText(text);
            });
        }
    }

    private static String extension(Track t) {
        String name = t.path().getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "audio" : name.substring(dot + 1);
    }

    private static int detail(GridPane grid, int row, String label, String text) {
        if (text == null || text.isBlank()) return row;
        grid.addRow(row, name(label), value(text));
        return row + 1;
    }

    private static Label name(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("inspector-name");
        l.setMinWidth(78);
        GridPane.setValignment(l, javafx.geometry.VPos.TOP);
        return l;
    }

    private static Label value(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("inspector-value");
        l.setWrapText(true);
        l.setMaxWidth(150);
        return l;
    }
}
