package com.bybobylab.ui.music;

import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Playlist;
import com.bybobylab.library.Track;
import com.bybobylab.library.TrackTags;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.DataFormat;

/**
 * What can be done with a selection of tracks, wherever it is shown: play, queue, add to a playlist, mark as
 * favourite, edit tags, reveal the file, remove from the library. Views build their context menus and
 * buttons from these so that the behaviour is the same everywhere. JavaFX thread; the work itself runs on
 * the I/O pool.
 */
final class TrackActions {
    /** Drag-and-drop payload: comma-separated ids of the dragged tracks. */
    static final DataFormat TRACK_IDS = new DataFormat("application/x-bybobylab-track-ids");

    private final MusicUi ui;

    TrackActions(MusicUi ui) { this.ui = ui; }

    // ------------------------------------------------------------------ playback
    /** Makes {@code tracks} the queue and plays the one at {@code index}. */
    void play(List<Track> tracks, int index) {
        if (!tracks.isEmpty()) ui.playback.playNow(tracks, Math.max(0, index));
    }

    /** Plays {@code tracks} in random order (switches shuffle on). */
    void playShuffled(List<Track> tracks) {
        if (tracks.isEmpty()) return;
        ui.playback.setShuffle(true);
        ui.playback.playNow(tracks, (int) (Math.random() * tracks.size()));
    }

    void playNext(List<Track> tracks) {
        if (tracks.isEmpty()) return;
        ui.playback.playNext(tracks);
        ui.shell.info(tracks.size() == 1 ? "\"" + tracks.get(0).title() + "\" plays next" : tracks.size() + " tracks play next");
    }

    void addToQueue(List<Track> tracks) {
        if (tracks.isEmpty()) return;
        ui.playback.addToQueue(tracks);
        ui.shell.info(MusicUi.count(tracks.size(), "track") + " added to the queue");
    }

    // ------------------------------------------------------------------ playlists and favourites
    void addToPlaylist(Playlist playlist, List<Track> tracks) {
        if (tracks.isEmpty()) return;
        List<Long> ids = tracks.stream().map(Track::id).toList();
        ui.background(() -> {
            ui.playlists.addTracks(playlist.id(), ids);
            return ids.size();
        }, added -> ui.shell.toast(MusicUi.count(added, "track") + " added to \"" + playlist.name() + "\"", Shell.ToastKind.SUCCESS));
    }

    /** Asks for a name and creates a playlist, optionally filled with {@code tracks}. */
    void createPlaylist(List<Track> tracks) {
        Optional<String> name = Dialogs.prompt(ui.shell.window(), "New playlist", "Name:", "");
        if (name.isEmpty()) return;
        List<Long> ids = tracks.stream().map(Track::id).toList();
        ui.background(() -> {
            Playlist created = ui.playlists.create(name.get());
            ui.playlists.addTracks(created.id(), ids);
            return created;
        }, created -> ui.shell.toast("Playlist \"" + created.name() + "\" created", Shell.ToastKind.SUCCESS));
    }

    void setFavorite(List<Track> tracks, boolean favorite) {
        List<Long> ids = tracks.stream().map(Track::id).toList();
        ui.change(() -> ids.forEach(id -> ui.library.setFavorite(id, favorite)));
    }

    void toggleFavorite(Track track) { setFavorite(List.of(track), !track.favorite()); }

    // ------------------------------------------------------------------ editing and removal
    /** Opens the tag editor and applies the result, reporting files whose tags could not be written. */
    void editTags(List<Track> tracks) {
        Optional<Function<Track, TrackTags>> edit = MetadataDialog.show(ui.shell.window(), tracks);
        if (edit.isEmpty()) return;
        List<Track> targets = List.copyOf(tracks);
        ui.background(() -> {
            List<String> problems = new ArrayList<>();
            for (Track t : targets) {
                LibraryService.EditResult result = ui.library.editTags(t.id(), edit.get().apply(t));
                if (!result.file().complete()) problems.add(t.path().getFileName() + ": " + result.file().problem());
            }
            return problems;
        }, problems -> {
            if (problems.isEmpty()) {
                ui.shell.toast(targets.size() == 1 ? "Tags saved" : "Tags of " + targets.size() + " tracks saved", Shell.ToastKind.SUCCESS);
                return;
            }
            StringBuilder text = new StringBuilder("The library has been updated, but the tags could not be written completely to "
                    + (problems.size() == 1 ? "this file" : problems.size() + " files") + ":\n\n");
            problems.stream().limit(12).forEach(p -> text.append(p).append('\n'));
            if (problems.size() > 12) text.append("... and ").append(problems.size() - 12).append(" more");
            Dialogs.error(ui.shell.window(), "Tags saved in the library only", text.toString());
        });
    }

    /** Removes tracks from the library after confirmation. The files stay where they are. */
    void removeFromLibrary(List<Track> tracks) {
        if (tracks.isEmpty()) return;
        String what = tracks.size() == 1 ? "\"" + tracks.get(0).title() + "\"" : tracks.size() + " tracks";
        if (!Dialogs.confirm(ui.shell.window(), "Remove from library", "Remove " + what + " from the library?\n\n"
                + "They also disappear from playlists, favourites and the listening history. The files on disk are not deleted.", "Remove")) return;
        List<Long> ids = tracks.stream().map(Track::id).toList();
        ui.background(() -> {
            ui.library.removeTracks(ids);
            return ids.size();
        }, removed -> ui.shell.info(MusicUi.count(removed, "track") + " removed from the library"));
    }

    /** Opens Windows Explorer with the track's file selected. */
    void showInExplorer(Track track) {
        ui.context.executors().io().execute(() -> {
            try {
                new ProcessBuilder("explorer.exe", "/select," + track.path()).start();
            } catch (IOException e) {
                ui.shell.error("Could not open the folder of " + track.path().getFileName() + ": " + e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ menus
    /**
     * The context menu for a selection of tracks.
     *
     * @param selection the selected tracks (not empty)
     * @param play      what "Play" does (usually: play the list the selection belongs to, starting at the selection)
     * @param extras    view-specific items inserted after the playlist entry (may be empty)
     */
    ContextMenu menu(List<Track> selection, Runnable play, List<MenuItem> extras) {
        boolean single = selection.size() == 1;
        ContextMenu menu = new ContextMenu();
        menu.getItems().add(item("Play", Icons.PLAY, play));
        menu.getItems().add(item("Play next", Icons.NEXT, () -> playNext(selection)));
        menu.getItems().add(item("Add to queue", Icons.QUEUE, () -> addToQueue(selection)));
        menu.getItems().add(new SeparatorMenuItem());
        menu.getItems().add(playlistMenu(selection));
        boolean allFavorites = selection.stream().allMatch(Track::favorite);
        menu.getItems().add(item(allFavorites ? "Remove from favourites" : "Add to favourites", allFavorites ? Icons.HEART_OUTLINE : Icons.HEART,
                () -> setFavorite(selection, !allFavorites)));
        if (!extras.isEmpty()) {
            menu.getItems().add(new SeparatorMenuItem());
            menu.getItems().addAll(extras);
        }
        menu.getItems().add(new SeparatorMenuItem());
        menu.getItems().add(item(single ? "Edit tags..." : "Edit tags of " + selection.size() + " tracks...", Icons.EDIT, () -> editTags(selection)));
        if (single) menu.getItems().add(item("Show in Explorer", Icons.FOLDER_OPEN, () -> showInExplorer(selection.get(0))));
        menu.getItems().add(new SeparatorMenuItem());
        menu.getItems().add(item("Remove from library...", Icons.TRASH, () -> removeFromLibrary(selection)));
        return menu;
    }

    /** "Add to playlist" sub-menu listing every playlist plus "New playlist...". */
    Menu playlistMenu(List<Track> selection) {
        Menu menu = new Menu("Add to playlist");
        menu.setGraphic(Icons.of(Icons.PLUS, 13));
        menu.getItems().add(item("New playlist...", Icons.PLUS, () -> createPlaylist(selection)));
        List<Playlist> playlists = ui.playlists.playlists();
        if (!playlists.isEmpty()) menu.getItems().add(new SeparatorMenuItem());
        for (Playlist p : playlists) menu.getItems().add(item(p.name(), null, () -> addToPlaylist(p, selection)));
        return menu;
    }

    static MenuItem item(String text, String icon, Runnable action) {
        MenuItem item = new MenuItem(text);
        if (icon != null) item.setGraphic(Icons.of(icon, 13));
        item.setOnAction(e -> action.run());
        return item;
    }

    /** Encodes track ids for the drag board. */
    static String encodeIds(List<Track> tracks) {
        StringBuilder b = new StringBuilder();
        for (Track t : tracks) b.append(b.length() == 0 ? "" : ",").append(t.id());
        return b.toString();
    }

    /** Resolves a drag-board payload back to tracks that are (still) in the library. */
    List<Track> decodeIds(Object payload) {
        List<Track> tracks = new ArrayList<>();
        if (!(payload instanceof String text)) return tracks;
        for (String part : text.split(",")) {
            try {
                ui.library.track(Long.parseLong(part.strip())).ifPresent(tracks::add);
            } catch (NumberFormatException ignored) {
                // not one of ours
            }
        }
        return tracks;
    }
}
