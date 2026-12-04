package com.bybobylab.ui.music;

import com.bybobylab.library.Lyrics;
import com.bybobylab.library.Track;
import com.bybobylab.ui.controls.Controls;
import java.util.Optional;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Lyrics of the current track next to its cover. Synchronised lyrics (.lrc) highlight the line being sung,
 * keep it in view and seek when a line is clicked; plain lyrics are simply shown.
 */
final class LyricsView extends MusicView {
    private static final double LINE_HEIGHT = 40;

    private final MusicUi ui;
    private final ArtworkView cover;
    private final Label title = new Label(), artist = new Label(), source = Controls.caption("");
    private final ListView<Lyrics.Line> lines = new ListView<>();
    private final Label placeholder = new Label();
    private final HBox root;
    private Lyrics lyrics = Lyrics.NONE;
    private long shownTrackId = -1;
    private int currentLine = -1;
    private long lastManualScroll;

    LyricsView(MusicUi ui) {
        this.ui = ui;
        setTitle("Lyrics");
        cover = new ArtworkView(ui.artwork, 260);
        title.getStyleClass().add("collection-name");
        title.setWrapText(true);
        artist.getStyleClass().add("subtitle");
        artist.setWrapText(true);
        VBox left = new VBox(10, cover, title, artist, source);
        left.setAlignment(Pos.TOP_LEFT);
        left.setMinWidth(260);
        left.setMaxWidth(260);

        lines.getStyleClass().add("lyrics-list");
        lines.setFixedCellSize(LINE_HEIGHT);
        lines.setCellFactory(l -> new LineCell());
        lines.setFocusTraversable(false);
        placeholder.setWrapText(true);
        placeholder.setMaxWidth(420);
        lines.setPlaceholder(placeholder);
        // scrolling by hand pauses the automatic following for a few seconds
        lines.setOnScroll(e -> lastManualScroll = System.currentTimeMillis());
        HBox.setHgrow(lines, Priority.ALWAYS);
        root = new HBox(24, left, lines);
        root.getStyleClass().add("lyrics-page");

        ui.clock.whileShowing(lines, this::follow);
    }

    @Override Node node() { return root; }

    @Override boolean searchable() { return false; }

    @Override
    void refresh() {
        Optional<Track> current = ui.playback.current();
        if (current.isEmpty()) {
            shownTrackId = -1;
            show(null, Lyrics.NONE);
            return;
        }
        Track track = current.get();
        title.setText(track.title());
        artist.setText(track.displayArtist() + (track.album().isBlank() ? "" : "\n" + track.album()));
        cover.show(track.artworkKey());
        if (track.id() == shownTrackId) return;
        shownTrackId = track.id();
        show(track, Lyrics.NONE);
        placeholder.setText("Looking for lyrics...");
        ui.background(() -> ui.library.lyrics(track), found -> {
            if (track.id() == shownTrackId) show(track, found);
        });
    }

    @Override void playbackChanged(long currentTrackId, boolean playing) {
        if (currentTrackId != shownTrackId) refresh();
    }

    private void show(Track track, Lyrics loaded) {
        lyrics = loaded;
        currentLine = -1;
        lines.getItems().setAll(loaded.lines());
        if (track == null) {
            title.setText("Nothing is playing");
            artist.setText("");
            cover.show("");
            source.setText("");
            placeholder.setText("Play a track to see its lyrics here.");
            setSubtitle("");
        } else if (loaded.isEmpty()) {
            source.setText("");
            placeholder.setText("No lyrics found for \"" + track.title() + "\".\n\nPut a file named \"" + baseName(track) + ".lrc\" (synchronised) or \""
                    + baseName(track) + ".txt\" next to the audio file, or store the lyrics in the file's lyrics tag.");
            setSubtitle("No lyrics");
        } else {
            source.setText((loaded.synced() ? "Synchronised lyrics" : "Lyrics") + " from " + loaded.source()
                    + (loaded.synced() ? "\nClick a line to jump there." : ""));
            setSubtitle(loaded.synced() ? "Synchronised" : "Plain text");
        }
    }

    private static String baseName(Track track) {
        String name = track.path().getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Once per frame while visible: move the highlight and keep it in view. */
    private void follow() {
        if (!lyrics.synced()) return;
        int line = lyrics.lineAt(ui.playback.position());
        if (line == currentLine) return;
        currentLine = line;
        lines.refresh();
        if (line >= 0 && System.currentTimeMillis() - lastManualScroll > 4000) {
            int visible = (int) Math.max(1, lines.getHeight() / LINE_HEIGHT);
            lines.scrollTo(Math.max(0, line - visible / 2 + 1));
        }
    }

    private final class LineCell extends ListCell<Lyrics.Line> {
        LineCell() {
            setOnMouseClicked(e -> {
                if (isEmpty() || getItem() == null || e.getButton() != MouseButton.PRIMARY || !lyrics.synced()) return;
                lastManualScroll = 0;
                ui.playback.seek(getItem().seconds());
            });
        }

        @Override
        protected void updateItem(Lyrics.Line line, boolean empty) {
            super.updateItem(line, empty);
            getStyleClass().removeAll("current", "sung", "clickable");
            if (empty || line == null) {
                setText(null);
                return;
            }
            setText(line.text().isEmpty() ? "♪" : line.text());
            if (lyrics.synced()) {
                getStyleClass().add("clickable");
                if (getIndex() == currentLine) getStyleClass().add("current");
                else if (getIndex() < currentLine) getStyleClass().add("sung");
            }
        }
    }
}
