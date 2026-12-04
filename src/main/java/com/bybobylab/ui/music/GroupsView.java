package com.bybobylab.ui.music;

import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import com.bybobylab.library.TrackGroup;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Predicate;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Artists or genres: the names on the left, the tracks of the selected one on the right.
 */
final class GroupsView extends MusicView {
    private final MusicUi ui;
    private final String singular;
    private final Callable<List<TrackGroup>> loader;
    private final ListView<TrackGroup> names = new ListView<>();
    private final CollectionHeader header;
    private final TrackTable table;
    private final HBox root;
    private List<TrackGroup> groups = List.of();
    private String filter = "";
    private String selectedName;
    private boolean updating;

    /**
     * @param singular "artist" or "genre"
     * @param loader   {@code library::artists} or {@code library::genres} (runs on the I/O pool)
     */
    GroupsView(MusicUi ui, Host host, String title, String singular, Callable<List<TrackGroup>> loader) {
        this.ui = ui;
        this.singular = singular;
        this.loader = loader;
        setTitle(title);

        names.getStyleClass().add("group-list");
        names.setCellFactory(l -> new GroupCell());
        names.setPrefWidth(236);
        names.setMinWidth(180);
        names.setPlaceholder(new Label("Nothing here yet"));
        names.getSelectionModel().selectedItemProperty().addListener((o, was, group) -> {
            if (updating || group == null) return;
            selectedName = group.name();
            showGroup(group);
        });

        header = new CollectionHeader(ui, 92);
        table = new TrackTable(ui);
        table.setSelectionListener(host::selected);
        VBox.setVgrow(table, Priority.ALWAYS);
        VBox right = new VBox(12, header, table);
        right.setMinWidth(0);
        HBox.setHgrow(right, Priority.ALWAYS);
        root = new HBox(14, names, right);
        root.setAlignment(Pos.TOP_LEFT);
    }

    @Override Node node() { return root; }

    @Override
    void refresh() {
        ui.background(loader, loaded -> {
            groups = loaded;
            showNames();
        });
    }

    @Override
    void setFilter(String query) {
        filter = query == null ? "" : query;
        showNames();
    }

    @Override List<Track> playableTracks() { return table.shownTracks(); }

    @Override void playbackChanged(long currentTrackId, boolean playing) { table.setPlaying(currentTrackId, playing); }

    private void showNames() {
        Predicate<Track> matches = LibraryService.matcher(filter);
        List<TrackGroup> shown = filter.isBlank() ? groups : groups.stream().filter(g -> g.tracks().stream().anyMatch(matches)).toList();
        updating = true;
        names.getItems().setAll(shown);
        TrackGroup select = shown.stream().filter(g -> g.name().equalsIgnoreCase(selectedName)).findFirst().orElse(shown.isEmpty() ? null : shown.get(0));
        if (select != null) names.getSelectionModel().select(select);
        updating = false;
        setSubtitle(MusicUi.count(shown.size(), singular));
        if (select == null) {
            header.show(singular, "", "", "");
            header.setActions();
            table.setTracks(List.of());
        } else {
            selectedName = select.name();
            showGroup(select);
        }
    }

    private void showGroup(TrackGroup group) {
        header.show(singular, group.name(), MusicUi.count(group.albumCount(), "album") + "  ·  " + MusicUi.summary(group.trackCount(), group.totalSeconds()),
                group.artworkKey());
        Button play = Controls.primaryButton("Play", Icons.PLAY);
        play.setOnAction(e -> ui.actions.play(table.shownTracks(), 0));
        Button shuffle = Controls.button("Shuffle", Icons.SHUFFLE);
        shuffle.setOnAction(e -> ui.actions.playShuffled(table.shownTracks()));
        Button queue = Controls.button("Add to queue", Icons.QUEUE);
        queue.setOnAction(e -> ui.actions.addToQueue(table.shownTracks()));
        header.setActions(play, shuffle, queue);
        table.setTracks(group.tracks());
        table.setFilter(group.name().toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT).strip()) ? "" : filter);
    }

    /** Name with a count line below. */
    private static final class GroupCell extends ListCell<TrackGroup> {
        private final Label name = new Label(), detail = new Label();
        private final VBox box = new VBox(1, name, detail);

        GroupCell() {
            name.getStyleClass().add("group-name");
            detail.getStyleClass().add("caption");
        }

        @Override
        protected void updateItem(TrackGroup group, boolean empty) {
            super.updateItem(group, empty);
            if (empty || group == null) {
                setGraphic(null);
                return;
            }
            name.setText(group.name());
            detail.setText(MusicUi.count(group.trackCount(), "song") + (group.albumCount() > 1 ? "  ·  " + group.albumCount() + " albums" : ""));
            setGraphic(box);
        }
    }
}
