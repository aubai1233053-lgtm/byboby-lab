package com.bybobylab.ui.music;

import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;

/**
 * The track list used throughout the workspace: a virtualised, sortable, filterable table with multiple
 * selection, a context menu, double-click to play, a favourite column, drag-out (to playlists and the queue)
 * and - when a reorder handler is set - drag-and-drop reordering.
 *
 * <p>Rows remember their index in the list that was given to {@link #setTracks}, so a view whose list may
 * contain the same track twice (a playlist) can map selected rows back to its own entries.
 */
final class TrackTable extends TableView<TrackTable.Row> {

    /** One displayed row: the track and its position in the list given to {@link #setTracks}. */
    record Row(int sourceIndex, Track track) {}

    /** What the first column shows. */
    enum Numbering { POSITION, TRACK_NUMBER }

    private final MusicUi ui;
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final FilteredList<Row> filtered = new FilteredList<>(rows);
    private final SortedList<Row> sorted = new SortedList<>(filtered);
    private final TableColumn<Row, Row> numberColumn = new TableColumn<>("#");
    private final TableColumn<Row, String> genreColumn, yearColumn, albumColumn;
    private final TableColumn<Row, Number> playsColumn;
    private Numbering numbering = Numbering.POSITION;
    private long playingTrackId = -1;
    private boolean playingNow;
    private Consumer<List<Track>> selectionListener = selection -> { };
    private Function<List<Row>, List<MenuItem>> extraMenuItems = selection -> List.of();
    private BiConsumer<Integer, Integer> reorderHandler;
    private Consumer<List<Row>> deleteHandler;
    private Node emptyPlaceholder = new Label("No tracks");
    private final Label noMatch = new Label("No track here matches the search.");
    private boolean filtering;

    TrackTable(MusicUi ui) {
        this.ui = ui;
        getStyleClass().add("track-table");
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        setItems(sorted);
        sorted.comparatorProperty().bind(comparatorProperty());
        showPlaceholder();

        numberColumn.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        numberColumn.setCellFactory(c -> new NumberCell());
        numberColumn.setComparator((a, b) -> numbering == Numbering.TRACK_NUMBER ? Integer.compare(a.track().trackNumber(), b.track().trackNumber())
                : Integer.compare(a.sourceIndex(), b.sourceIndex()));
        fixed(numberColumn, 44);

        TableColumn<Row, Row> title = new TableColumn<>("TITLE");
        title.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        title.setCellFactory(c -> new TitleCell());
        title.setComparator((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.track().title(), b.track().title()));
        title.setPrefWidth(250);
        title.setMinWidth(110);
        TableColumn<Row, String> artist = text("ARTIST", Track::displayArtist, 170);
        albumColumn = text("ALBUM", Track::displayAlbum, 170);
        genreColumn = text("GENRE", Track::genre, 124);
        yearColumn = text("YEAR", t -> t.year() > 0 ? Integer.toString(t.year()) : "", 56);
        fixed(yearColumn, 56);

        TableColumn<Row, Number> time = new TableColumn<>("TIME");
        time.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().track().durationSeconds()));
        time.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Number seconds, boolean empty) {
                super.updateItem(seconds, empty);
                setText(empty || seconds == null ? null : Fx.time(seconds.doubleValue()));
            }
        });
        time.getStyleClass().add("numeric-column");
        fixed(time, 62);

        playsColumn = new TableColumn<>("PLAYS");
        playsColumn.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().track().playCount()));
        playsColumn.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Number plays, boolean empty) {
                super.updateItem(plays, empty);
                setText(empty || plays == null || plays.intValue() == 0 ? null : plays.toString());
            }
        });
        playsColumn.getStyleClass().add("numeric-column");
        fixed(playsColumn, 58);

        TableColumn<Row, Row> favorite = new TableColumn<>();
        favorite.setGraphic(Icons.of(Icons.HEART, 11));
        favorite.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        favorite.setCellFactory(c -> new FavoriteCell());
        favorite.setComparator((a, b) -> Boolean.compare(b.track().favorite(), a.track().favorite()));
        fixed(favorite, 40);

        getColumns().add(numberColumn);
        getColumns().add(title);
        getColumns().add(artist);
        getColumns().add(albumColumn);
        getColumns().add(genreColumn);
        getColumns().add(yearColumn);
        getColumns().add(time);
        getColumns().add(playsColumn);
        getColumns().add(favorite);

        setRowFactory(t -> new TrackRow());
        getSelectionModel().getSelectedItems().addListener((ListChangeListener<Row>) change -> selectionListener.accept(selectedTracks()));
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER && !getSelectionModel().isEmpty()) {
                activate(getSelectionModel().getSelectedIndex());
                e.consume();
            } else if (e.getCode() == KeyCode.DELETE && deleteHandler != null && !getSelectionModel().isEmpty()) {
                deleteHandler.accept(selectedRows());
                e.consume();
            }
        });
        // narrow layouts drop the least important columns instead of squeezing every title
        widthProperty().addListener((o, was, width) -> adaptColumns(width.doubleValue()));
    }

    // ------------------------------------------------------------------ configuration
    void setNumbering(Numbering mode) { numbering = mode; }

    void hideAlbumColumn() { albumColumn.setVisible(false); }

    /** Called with the selected tracks whenever the selection changes. */
    void setSelectionListener(Consumer<List<Track>> listener) { selectionListener = listener; }

    /** Adds view-specific items to the context menu ("Remove from playlist", "Move up" ...). */
    void setExtraMenuItems(Function<List<Row>, List<MenuItem>> items) { extraMenuItems = items; }

    /** What the Delete key does with the selected rows (nothing when unset). */
    void setDeleteHandler(Consumer<List<Row>> handler) { deleteHandler = handler; }

    /**
     * Enables reordering by dragging a row onto another: the handler receives the source indexes
     * (from, to). Sorting is switched off, since the order now means something.
     */
    void setReorderHandler(BiConsumer<Integer, Integer> handler) {
        reorderHandler = handler;
        for (TableColumn<Row, ?> column : getColumns()) column.setSortable(false);
    }

    // ------------------------------------------------------------------ content
    /** Replaces the rows, keeping the selection (by position and track) and the scroll position where possible. */
    void setTracks(List<Track> tracks) {
        Set<Long> selectedIds = new HashSet<>();
        Set<Integer> selectedSources = new HashSet<>();
        for (Row r : getSelectionModel().getSelectedItems()) {
            if (r == null) continue;
            selectedIds.add(r.track().id());
            selectedSources.add(r.sourceIndex());
        }
        List<Row> fresh = new ArrayList<>(tracks.size());
        for (int i = 0; i < tracks.size(); i++) fresh.add(new Row(i, tracks.get(i)));
        rows.setAll(fresh);
        showPlaceholder();
        if (!selectedIds.isEmpty()) {
            getSelectionModel().clearSelection();
            boolean exact = fresh.stream().filter(r -> selectedSources.contains(r.sourceIndex())).allMatch(r -> selectedIds.contains(r.track().id()));
            for (int i = 0; i < sorted.size(); i++) {
                Row r = sorted.get(i);
                if (selectedIds.contains(r.track().id()) && (!exact || selectedSources.contains(r.sourceIndex()))) getSelectionModel().select(i);
            }
        }
    }

    /** Shows only tracks matching the library's search rule; blank shows all. */
    void setFilter(String query) {
        Predicate<Track> matches = LibraryService.matcher(query);
        filtered.setPredicate(row -> matches.test(row.track()));
        filtering = query != null && !query.isBlank();
        showPlaceholder();
    }

    /** What the table shows while its page has no tracks at all. A search that finds nothing says that instead. */
    void setEmptyPlaceholder(Node node) {
        emptyPlaceholder = node;
        showPlaceholder();
    }

    private void showPlaceholder() { setPlaceholder(filtering && !rows.isEmpty() ? noMatch : emptyPlaceholder); }

    /** The tracks as displayed (filtered and sorted). */
    List<Track> shownTracks() { return sorted.stream().map(Row::track).toList(); }

    int shownCount() { return sorted.size(); }

    double shownSeconds() { return sorted.stream().mapToDouble(r -> r.track().durationSeconds()).sum(); }

    List<Row> selectedRows() { return getSelectionModel().getSelectedItems().stream().filter(r -> r != null).toList(); }

    List<Track> selectedTracks() { return selectedRows().stream().map(Row::track).toList(); }

    /** Marks the rows of the track that is loaded in the player. */
    void setPlaying(long trackId, boolean playing) {
        if (trackId == playingTrackId && playing == playingNow) return;
        playingTrackId = trackId;
        playingNow = playing;
        refresh();
    }

    /** Selects the first row of the given track and scrolls to it. */
    void reveal(long trackId) {
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).track().id() == trackId) {
                getSelectionModel().clearAndSelect(i);
                scrollTo(Math.max(0, i - 3));
                return;
            }
        }
    }

    /** Selects the row that shows the given position of the source list (after a reorder). */
    void selectSource(int sourceIndex) {
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).sourceIndex() == sourceIndex) {
                getSelectionModel().clearAndSelect(i);
                scrollTo(Math.max(0, i - 3));
                return;
            }
        }
    }

    private void activate(int displayIndex) {
        if (displayIndex >= 0 && displayIndex < sorted.size()) ui.actions.play(shownTracks(), displayIndex);
    }

    private void adaptColumns(double width) {
        genreColumn.setVisible(width >= 760);
        playsColumn.setVisible(width >= 680);
        yearColumn.setVisible(width >= 600);
    }

    private TableColumn<Row, String> text(String title, Function<Track, String> value, double prefWidth) {
        TableColumn<Row, String> column = new TableColumn<>(title);
        column.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(value.apply(c.getValue().track())));
        column.setComparator(String.CASE_INSENSITIVE_ORDER);
        column.setPrefWidth(prefWidth);
        column.setMinWidth(70);
        return column;
    }

    private static void fixed(TableColumn<?, ?> column, double width) {
        column.setMinWidth(width);
        column.setPrefWidth(width);
        column.setMaxWidth(width);
        column.setResizable(false);
    }

    // ------------------------------------------------------------------ cells
    /** Position or track number; a play / pause mark on the track that is loaded in the player. */
    private final class NumberCell extends TableCell<Row, Row> {
        NumberCell() {
            getStyleClass().add("number-cell");
            setAlignment(Pos.CENTER_RIGHT);
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                setText(null);
                setGraphic(null);
            } else if (row.track().id() == playingTrackId) {
                setText(null);
                Node mark = Icons.of(playingNow ? Icons.VOLUME : Icons.PAUSE, 12);
                mark.getStyleClass().add("accent");
                setGraphic(mark);
            } else {
                setGraphic(null);
                int n = numbering == Numbering.TRACK_NUMBER ? row.track().trackNumber() : row.sourceIndex() + 1;
                setText(n > 0 ? Integer.toString(n) : "");
            }
        }
    }

    /** Title, with a warning mark when the file is missing. */
    private static final class TitleCell extends TableCell<Row, Row> {
        TitleCell() {
            getStyleClass().add("title-cell");
            setContentDisplay(ContentDisplay.RIGHT);
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            setText(empty || row == null ? null : row.track().title());
            if (!empty && row != null && row.track().missing()) {
                Node warning = Icons.of(Icons.WARNING, 12);
                warning.getStyleClass().add("danger");
                setGraphic(warning);
                setTooltip(new javafx.scene.control.Tooltip("The file is missing: " + row.track().path()));
            } else {
                setGraphic(null);
                setTooltip(null);
            }
        }
    }

    /** A heart that toggles the favourite. */
    private final class FavoriteCell extends TableCell<Row, Row> {
        private final Button button = new Button();

        FavoriteCell() {
            button.getStyleClass().add("favorite-button");
            button.setFocusTraversable(false);
            button.setOnAction(e -> {
                if (getItem() != null) ui.actions.toggleFavorite(getItem().track());
            });
            setAlignment(Pos.CENTER);
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                setGraphic(null);
                return;
            }
            boolean favorite = row.track().favorite();
            Node heart = Icons.of(favorite ? Icons.HEART : Icons.HEART_OUTLINE, 13);
            heart.getStyleClass().add(favorite ? "accent" : "dim");
            button.setGraphic(heart);
            setGraphic(button);
        }
    }

    /** Row behaviour: double-click, context menu, drag source, optional drop target, state style classes. */
    private final class TrackRow extends TableRow<Row> {
        TrackRow() {
            setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !isEmpty()) activate(getIndex());
            });
            setOnContextMenuRequested(e -> {
                if (isEmpty()) return;
                if (!isSelected()) getTableView().getSelectionModel().clearAndSelect(getIndex());
                List<Row> selection = selectedRows();
                int index = getIndex();
                ui.actions.menu(selection.stream().map(Row::track).toList(), () -> activate(index), extraMenuItems.apply(selection))
                        .show(this, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            setOnDragDetected(e -> {
                if (isEmpty()) return;
                if (!isSelected()) getTableView().getSelectionModel().clearAndSelect(getIndex());
                Dragboard board = startDragAndDrop(TransferMode.COPY_OR_MOVE);
                ClipboardContent content = new ClipboardContent();
                content.put(TrackActions.TRACK_IDS, TrackActions.encodeIds(selectedTracks()));
                content.putString("row:" + getItem().sourceIndex());
                board.setContent(content);
                e.consume();
            });
            setOnDragOver(e -> {
                if (reorderHandler != null && !isEmpty() && e.getGestureSource() instanceof TrackRow source && source.getTableView() == getTableView()
                        && source != this) {
                    e.acceptTransferModes(TransferMode.MOVE);
                    e.consume();
                }
            });
            setOnDragEntered(e -> {
                if (reorderHandler != null && !isEmpty() && e.getGestureSource() instanceof TrackRow source && source.getTableView() == getTableView()) {
                    getStyleClass().add("drop-target");
                }
            });
            setOnDragExited(e -> getStyleClass().remove("drop-target"));
            setOnDragDropped(e -> {
                String text = e.getDragboard().getString();
                boolean done = false;
                if (reorderHandler != null && !isEmpty() && text != null && text.startsWith("row:")) {
                    try {
                        reorderHandler.accept(Integer.parseInt(text.substring(4)), getItem().sourceIndex());
                        done = true;
                    } catch (NumberFormatException ignored) {
                        // not a row of this table
                    }
                }
                e.setDropCompleted(done);
                e.consume();
            });
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            getStyleClass().removeAll("playing", "missing");
            if (empty || row == null) return;
            if (row.track().id() == playingTrackId) getStyleClass().add("playing");
            if (row.track().missing()) getStyleClass().add("missing");
        }
    }
}
