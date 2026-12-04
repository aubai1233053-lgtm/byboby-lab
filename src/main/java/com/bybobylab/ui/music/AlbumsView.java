package com.bybobylab.ui.music;

import com.bybobylab.library.Album;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * Albums as a grid of covers; a click opens the album with its tracks. The grid is a virtualised list whose
 * rows hold as many tiles as fit the width, so thousands of albums cost no more than a screenful.
 */
final class AlbumsView extends MusicView {
    private static final double TILE = 156, GAP = 16;

    private final MusicUi ui;
    private final StackPane root = new StackPane();
    private final ListView<List<Album>> grid = new ListView<>();
    private final CollectionHeader header;
    private final TrackTable table;
    private final VBox detail;
    private List<Album> albums = List.of();
    private String filter = "";
    private int columns = 1;
    private String openKey;        // identity of the album shown in the detail page; null = grid

    AlbumsView(MusicUi ui, Host host) {
        this.ui = ui;
        setTitle("Albums");
        grid.getStyleClass().add("album-grid");
        grid.setCellFactory(l -> new RowCell());
        grid.setFocusTraversable(false);
        Label empty = new Label("No albums yet - import some music.");
        grid.setPlaceholder(empty);
        grid.widthProperty().addListener((o, was, w) -> {
            int fit = Math.max(1, (int) ((w.doubleValue() - 34) / (TILE + GAP)));
            if (fit != columns) {
                columns = fit;
                layoutGrid();
            }
        });

        header = new CollectionHeader(ui, 148);
        table = new TrackTable(ui);
        table.setNumbering(TrackTable.Numbering.TRACK_NUMBER);
        table.hideAlbumColumn();
        table.setSelectionListener(host::selected);
        VBox.setVgrow(table, Priority.ALWAYS);
        detail = new VBox(12, header, table);
        root.getChildren().addAll(grid, detail);
        Fx.setShown(detail, false);
    }

    @Override Node node() { return root; }

    @Override
    void refresh() {
        ui.background(ui.library::albums, loaded -> {
            albums = loaded;
            layoutGrid();
            if (openKey != null) {
                Album open = albums.stream().filter(a -> key(a).equals(openKey)).findFirst().orElse(null);
                if (open == null) showGrid();
                else showDetail(open);
            } else {
                updateSubtitle();
            }
        });
    }

    @Override
    void setFilter(String query) {
        filter = query == null ? "" : query;
        table.setFilter(filter);
        layoutGrid();
        updateSubtitle();
    }

    @Override List<Track> playableTracks() { return openKey != null ? table.shownTracks() : visibleAlbums().stream().flatMap(a -> a.tracks().stream()).toList(); }

    @Override void playbackChanged(long currentTrackId, boolean playing) { table.setPlaying(currentTrackId, playing); }

    /** Opens the first album (used for the verification screenshot of the album page). */
    void openFirst() {
        if (!albums.isEmpty()) showDetail(albums.get(0));
        else ui.background(ui.library::albums, loaded -> {
            albums = loaded;
            if (!albums.isEmpty()) showDetail(albums.get(0));
        });
    }

    /** Back to the grid. */
    void showGrid() {
        openKey = null;
        setTitle("Albums");
        Fx.setShown(detail, false);
        Fx.setShown(grid, true);
        updateSubtitle();
    }

    private void showDetail(Album album) {
        openKey = key(album);
        setTitle("Albums");
        header.show("Album", album.title(), album.artist() + (album.year() > 0 ? "  ·  " + album.year() : "") + "  ·  "
                + MusicUi.summary(album.trackCount(), album.totalSeconds()), album.artworkKey());
        Button back = Controls.button("All albums", Icons.CHEVRON_LEFT);
        back.setOnAction(e -> showGrid());
        Button play = Controls.primaryButton("Play", Icons.PLAY);
        play.setOnAction(e -> ui.actions.play(album.tracks(), 0));
        Button shuffle = Controls.button("Shuffle", Icons.SHUFFLE);
        shuffle.setOnAction(e -> ui.actions.playShuffled(album.tracks()));
        Button queue = Controls.button("Add to queue", Icons.QUEUE);
        queue.setOnAction(e -> ui.actions.addToQueue(album.tracks()));
        header.setActions(play, shuffle, queue, back);
        table.setTracks(album.tracks());
        Fx.setShown(grid, false);
        Fx.setShown(detail, true);
        setSubtitle(album.title() + "  ·  " + album.artist());
    }

    private static String key(Album album) { return album.artist().toLowerCase(Locale.ROOT) + '\u0000' + album.title().toLowerCase(Locale.ROOT); }

    private List<Album> visibleAlbums() {
        if (filter.isBlank()) return albums;
        Predicate<Track> matches = LibraryService.matcher(filter);
        return albums.stream().filter(a -> a.tracks().stream().anyMatch(matches)).toList();
    }

    private void layoutGrid() {
        List<Album> shown = visibleAlbums();
        List<List<Album>> rows = new ArrayList<>();
        for (int i = 0; i < shown.size(); i += columns) rows.add(shown.subList(i, Math.min(shown.size(), i + columns)));
        grid.getItems().setAll(rows);
    }

    private void updateSubtitle() {
        if (openKey == null) setSubtitle(MusicUi.count(visibleAlbums().size(), "album"));
    }

    /** One row of the grid. */
    private final class RowCell extends ListCell<List<Album>> {
        private final HBox box = new HBox(GAP);

        RowCell() {
            box.setAlignment(Pos.TOP_LEFT);
            setGraphic(box);
        }

        @Override
        protected void updateItem(List<Album> row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                box.getChildren().clear();
                return;
            }
            // reuse the tiles of this cell: only as many are created as fit one row
            while (box.getChildren().size() > row.size()) box.getChildren().remove(box.getChildren().size() - 1);
            while (box.getChildren().size() < row.size()) box.getChildren().add(new Tile());
            for (int i = 0; i < row.size(); i++) ((Tile) box.getChildren().get(i)).show(row.get(i));
        }
    }

    /** Cover, title and artist of one album. */
    private final class Tile extends VBox {
        private final ArtworkView cover = new ArtworkView(ui.artwork, TILE);
        private final Label title = new Label(), artist = new Label();
        private Album album;

        Tile() {
            super(6);
            getStyleClass().add("album-tile");
            setPrefWidth(TILE);
            setMaxWidth(TILE);
            title.getStyleClass().add("album-tile-title");
            artist.getStyleClass().add("caption");
            title.setMaxWidth(TILE);
            artist.setMaxWidth(TILE);
            artist.setWrapText(false);
            getChildren().addAll(cover, title, artist);
            setOnMouseClicked(e -> {
                if (album != null && e.getButton() == MouseButton.PRIMARY) showDetail(album);
            });
            setOnContextMenuRequested(e -> {
                if (album == null) return;
                Album target = album;
                ContextMenu menu = new ContextMenu(TrackActions.item("Play", Icons.PLAY, () -> ui.actions.play(target.tracks(), 0)),
                        TrackActions.item("Shuffle", Icons.SHUFFLE, () -> ui.actions.playShuffled(target.tracks())),
                        TrackActions.item("Play next", Icons.NEXT, () -> ui.actions.playNext(target.tracks())),
                        TrackActions.item("Add to queue", Icons.QUEUE, () -> ui.actions.addToQueue(target.tracks())),
                        ui.actions.playlistMenu(target.tracks()));
                menu.show(this, e.getScreenX(), e.getScreenY());
                e.consume();
            });
        }

        void show(Album shown) {
            album = shown;
            cover.show(shown.artworkKey());
            title.setText(shown.title());
            artist.setText(shown.artist() + (shown.year() > 0 ? "  ·  " + shown.year() : ""));
        }
    }
}
