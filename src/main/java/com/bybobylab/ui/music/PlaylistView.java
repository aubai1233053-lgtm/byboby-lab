package com.bybobylab.ui.music;

import com.bybobylab.library.Playlist;
import com.bybobylab.library.Track;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import java.util.List;
import java.util.Optional;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * One playlist: its tracks in order, with rename / delete and add, remove and reorder (drag a row onto
 * another, or the move buttons). Every change is stored immediately by the {@code PlaylistService}.
 */
final class PlaylistView extends MusicView {
    private record Loaded(Optional<Playlist> playlist, List<Playlist.Entry> entries) {}

    private final MusicUi ui;
    private final Host host;
    private final CollectionHeader header;
    private final TrackTable table;
    private final VBox root;
    private final Button up = Controls.iconButton(MusicIcons.CHEVRON_UP, "Move the selected track up", 12),
            down = Controls.iconButton(Icons.CHEVRON_DOWN, "Move the selected track down", 12),
            remove = Controls.iconButton(Icons.CLOSE, "Remove the selected tracks from this playlist (Delete)", 12);
    private long playlistId = -1;
    private List<Playlist.Entry> entries = List.of();
    private int selectAfterRefresh = -1;

    PlaylistView(MusicUi ui, Host host) {
        this.ui = ui;
        this.host = host;
        header = new CollectionHeader(ui, 92);
        table = new TrackTable(ui);
        table.setEmptyPlaceholder(new Label("This playlist is empty.\nDrag tracks onto its name on the left, or use \"Add to playlist\" from any track's menu."));
        table.setReorderHandler(this::move);
        table.setDeleteHandler(this::removeRows);
        table.setExtraMenuItems(rows -> List.of(
                TrackActions.item("Remove from this playlist", Icons.CLOSE, () -> removeRows(rows)),
                disabledUnless(rows.size() == 1 && rows.get(0).sourceIndex() > 0,
                        TrackActions.item("Move up", null, () -> move(rows.get(0).sourceIndex(), rows.get(0).sourceIndex() - 1))),
                disabledUnless(rows.size() == 1 && rows.get(0).sourceIndex() < entries.size() - 1,
                        TrackActions.item("Move down", null, () -> move(rows.get(0).sourceIndex(), rows.get(0).sourceIndex() + 1)))));
        table.setSelectionListener(selection -> {
            host.selected(selection);
            updateButtons();
        });
        up.setOnAction(e -> moveSelected(-1));
        down.setOnAction(e -> moveSelected(1));
        remove.setOnAction(e -> removeRows(table.selectedRows()));
        VBox.setVgrow(table, Priority.ALWAYS);
        root = new VBox(12, header, table);
    }

    /** Shows another playlist. */
    void open(long id) {
        if (id != playlistId) {
            playlistId = id;
            entries = List.of();
            table.setTracks(List.of());
            table.getSelectionModel().clearSelection();
        }
        refresh();
    }

    long playlistId() { return playlistId; }

    @Override Node node() { return root; }

    @Override
    void refresh() {
        long id = playlistId;
        if (id < 0) return;
        ui.background(() -> new Loaded(ui.playlists.playlist(id), ui.playlists.entries(id)), loaded -> {
            if (id != playlistId) return;  // the user has moved on
            if (loaded.playlist().isEmpty()) {
                host.navigate(Route.of(Route.Kind.ALL_SONGS));
                return;
            }
            show(loaded.playlist().get(), loaded.entries());
        });
    }

    @Override void setFilter(String query) { table.setFilter(query); }

    @Override List<Track> playableTracks() { return table.shownTracks(); }

    @Override void playbackChanged(long currentTrackId, boolean playing) { table.setPlaying(currentTrackId, playing); }

    private void show(Playlist playlist, List<Playlist.Entry> loaded) {
        entries = loaded;
        List<Track> tracks = loaded.stream().map(Playlist.Entry::track).toList();
        setTitle("Playlist");
        setSubtitle(playlist.name());
        String cover = tracks.stream().map(Track::artworkKey).filter(k -> !k.isEmpty()).findFirst().orElse("");
        header.show("Playlist", playlist.name(), MusicUi.summary(tracks.size(), playlist.totalSeconds()), cover);

        Button play = Controls.primaryButton("Play", Icons.PLAY);
        play.setOnAction(e -> ui.actions.play(table.shownTracks(), 0));
        play.setDisable(tracks.isEmpty());
        Button shuffle = Controls.button("Shuffle", Icons.SHUFFLE);
        shuffle.setOnAction(e -> ui.actions.playShuffled(table.shownTracks()));
        shuffle.setDisable(tracks.isEmpty());
        Button rename = Controls.iconButton(Icons.EDIT, "Rename this playlist");
        rename.setOnAction(e -> rename(playlist));
        Button delete = Controls.iconButton(Icons.TRASH, "Delete this playlist");
        delete.setOnAction(e -> delete(playlist));
        Separator divider = new Separator(javafx.geometry.Orientation.VERTICAL);
        header.setActions(play, shuffle, divider, up, down, remove, Controls.spacer(), rename, delete);

        table.setTracks(tracks);
        if (selectAfterRefresh >= 0) {
            table.selectSource(selectAfterRefresh);
            selectAfterRefresh = -1;
        }
        updateButtons();
    }

    private void updateButtons() {
        List<TrackTable.Row> rows = table.selectedRows();
        boolean one = rows.size() == 1;
        up.setDisable(!one || rows.get(0).sourceIndex() == 0);
        down.setDisable(!one || rows.get(0).sourceIndex() >= entries.size() - 1);
        remove.setDisable(rows.isEmpty());
    }

    private void moveSelected(int by) {
        List<TrackTable.Row> rows = table.selectedRows();
        if (rows.size() == 1) move(rows.get(0).sourceIndex(), rows.get(0).sourceIndex() + by);
    }

    private void move(int from, int to) {
        if (from == to || to < 0 || to >= entries.size()) return;
        long id = playlistId;
        selectAfterRefresh = to;
        ui.change(() -> ui.playlists.move(id, from, to));   // the PLAYLISTS change event refreshes this page
    }

    private void removeRows(List<TrackTable.Row> rows) {
        List<Long> ids = rows.stream().filter(r -> r.sourceIndex() < entries.size()).map(r -> entries.get(r.sourceIndex()).entryId()).toList();
        if (ids.isEmpty()) return;
        long id = playlistId;
        ui.change(() -> ui.playlists.removeEntries(id, ids));
    }

    private void rename(Playlist playlist) {
        Dialogs.prompt(ui.shell.window(), "Rename playlist", "Name:", playlist.name()).ifPresent(name -> ui.change(() -> ui.playlists.rename(playlist.id(), name)));
    }

    private void delete(Playlist playlist) {
        if (!Dialogs.confirm(ui.shell.window(), "Delete playlist", "Delete the playlist \"" + playlist.name() + "\"?\n\nThe tracks stay in the library.", "Delete")) return;
        ui.background(() -> {
            ui.playlists.delete(playlist.id());
            return playlist.name();
        }, name -> {
            ui.shell.toast("Playlist \"" + name + "\" deleted", Shell.ToastKind.INFO);
            host.navigate(Route.of(Route.Kind.ALL_SONGS));
        });
    }

    private static MenuItem disabledUnless(boolean enabled, MenuItem item) {
        item.setDisable(!enabled);
        return item;
    }
}
