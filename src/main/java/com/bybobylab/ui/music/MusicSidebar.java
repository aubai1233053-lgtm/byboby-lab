package com.bybobylab.ui.music;

import com.bybobylab.library.Playlist;
import com.bybobylab.library.Track;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.music.MusicView.Route;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The navigation inside the MUSIC workspace: the library sections, the playlists (which also accept tracks
 * dropped onto them) and the player pages.
 */
final class MusicSidebar extends VBox {
    private final MusicUi ui;
    private final Consumer<Route> navigate;
    private final Map<Route, ToggleButton> items = new LinkedHashMap<>();
    private final VBox playlistBox = new VBox(1);
    private final Label noPlaylists = Controls.caption("No playlists yet");
    private Route selected;
    private List<Playlist> playlists = List.of();

    MusicSidebar(MusicUi ui, Consumer<Route> navigate) {
        this.ui = ui;
        this.navigate = navigate;
        getStyleClass().add("music-sidebar");

        VBox library = new VBox(1, item(Route.of(Route.Kind.ALL_SONGS), "All Songs", Icons.MUSIC), item(Route.of(Route.Kind.ALBUMS), "Albums", Icons.ALBUM),
                item(Route.of(Route.Kind.ARTISTS), "Artists", Icons.PERSON), item(Route.of(Route.Kind.GENRES), "Genres", MusicIcons.GENRE),
                item(Route.of(Route.Kind.FAVORITES), "Favorites", Icons.HEART), item(Route.of(Route.Kind.RECENTLY_PLAYED), "Recently Played", MusicIcons.HISTORY),
                item(Route.of(Route.Kind.RECENTLY_ADDED), "Recently Added", MusicIcons.STAR), item(Route.of(Route.Kind.WEB_SEARCHES), "Web Searches", Icons.SEARCH));
        VBox player = new VBox(1, item(Route.of(Route.Kind.QUEUE), "Queue", Icons.QUEUE), item(Route.of(Route.Kind.EQUALIZER), "Equalizer", Icons.EQUALIZER),
                item(Route.of(Route.Kind.LYRICS), "Lyrics", Icons.LYRICS), item(Route.of(Route.Kind.STATISTICS), "Statistics", MusicIcons.CHART));

        Button add = Controls.iconButton(Icons.PLUS, "New playlist", 12);
        add.setOnAction(e -> ui.actions.createPlaylist(List.of()));
        HBox playlistHeading = new HBox(section("Playlists"), Controls.spacer(), add);
        playlistHeading.setAlignment(Pos.CENTER_LEFT);
        noPlaylists.getStyleClass().add("sidebar-hint");
        // library and playlists scroll together when the window is short or the playlists are many;
        // the player pages stay pinned at the bottom
        VBox scrolling = new VBox(1, section("Library"), library, playlistHeading, playlistBox);
        ScrollPane scroll = new ScrollPane(scrolling);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("sidebar-scroll");
        scroll.setMinHeight(0);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(scroll, section("Player"), player);
        refreshPlaylists();
    }

    private static Label section(String name) {
        Label l = Controls.heading(name);
        l.getStyleClass().add("sidebar-section");
        return l;
    }

    private ToggleButton item(Route route, String text, String icon) {
        ToggleButton button = new ToggleButton(text);
        button.setGraphic(Icons.of(icon, 15));
        button.getStyleClass().setAll("music-nav-item");
        button.setFocusTraversable(false);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setOnAction(e -> {
            button.setSelected(true);  // an entry is left by choosing another one, not by clicking it again
            navigate.accept(route);
        });
        items.put(route, button);
        return button;
    }

    /** Marks the entry of the page that is showing. */
    void select(Route route) {
        selected = route;
        items.forEach((r, button) -> button.setSelected(r.equals(route)));
    }

    /** The playlists as last loaded (for the screenshot states and shortcuts). */
    List<Playlist> playlists() { return playlists; }

    /** Reloads the playlist entries. */
    void refreshPlaylists() {
        ui.background(ui.playlists::playlists, loaded -> {
            playlists = loaded;
            items.keySet().removeIf(r -> r.kind() == Route.Kind.PLAYLIST);
            List<javafx.scene.Node> nodes = new ArrayList<>();
            for (Playlist p : loaded) nodes.add(playlistItem(p));
            if (nodes.isEmpty()) nodes.add(noPlaylists);
            playlistBox.getChildren().setAll(nodes);
            if (selected != null) select(selected);
        });
    }

    private ToggleButton playlistItem(Playlist playlist) {
        Route route = Route.playlist(playlist.id());
        ToggleButton button = item(route, playlist.name(), MusicIcons.PLAYLIST);
        button.setTooltip(new Tooltip(playlist.name() + "  ·  " + MusicUi.summary(playlist.trackCount(), playlist.totalSeconds())));
        button.setOnContextMenuRequested(e -> {
            ContextMenu menu = new ContextMenu(
                    TrackActions.item("Play", Icons.PLAY, () -> ui.background(() -> ui.playlists.tracks(playlist.id()), tracks -> ui.actions.play(tracks, 0))),
                    TrackActions.item("Shuffle", Icons.SHUFFLE, () -> ui.background(() -> ui.playlists.tracks(playlist.id()), ui.actions::playShuffled)),
                    TrackActions.item("Add to queue", Icons.QUEUE, () -> ui.background(() -> ui.playlists.tracks(playlist.id()), ui.actions::addToQueue)),
                    new SeparatorMenuItem(),
                    TrackActions.item("Rename...", Icons.EDIT, () -> Dialogs.prompt(ui.shell.window(), "Rename playlist", "Name:", playlist.name())
                            .ifPresent(name -> ui.change(() -> ui.playlists.rename(playlist.id(), name)))),
                    TrackActions.item("Delete...", Icons.TRASH, () -> delete(playlist)));
            menu.show(button, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        // tracks dragged from any list can be dropped onto a playlist
        button.setOnDragOver(e -> {
            if (e.getDragboard().hasContent(TrackActions.TRACK_IDS)) {
                e.acceptTransferModes(TransferMode.COPY_OR_MOVE);
                e.consume();
            }
        });
        button.setOnDragEntered(e -> {
            if (e.getDragboard().hasContent(TrackActions.TRACK_IDS)) button.getStyleClass().add("drop-target");
        });
        button.setOnDragExited(e -> button.getStyleClass().remove("drop-target"));
        button.setOnDragDropped(e -> {
            List<Track> tracks = ui.actions.decodeIds(e.getDragboard().getContent(TrackActions.TRACK_IDS));
            if (!tracks.isEmpty()) ui.actions.addToPlaylist(playlist, tracks);
            e.setDropCompleted(!tracks.isEmpty());
            e.consume();
        });
        return button;
    }

    private void delete(Playlist playlist) {
        if (!Dialogs.confirm(ui.shell.window(), "Delete playlist", "Delete the playlist \"" + playlist.name() + "\"?\n\nThe tracks stay in the library.", "Delete")) return;
        ui.background(() -> {
            ui.playlists.delete(playlist.id());
            return playlist.name();
        }, name -> {
            ui.shell.toast("Playlist \"" + name + "\" deleted", Shell.ToastKind.INFO);
            if (Route.playlist(playlist.id()).equals(selected)) navigate.accept(Route.of(Route.Kind.ALL_SONGS));
        });
    }
}
