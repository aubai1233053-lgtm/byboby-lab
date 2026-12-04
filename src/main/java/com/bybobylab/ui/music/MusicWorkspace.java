package com.bybobylab.ui.music;

import com.bybobylab.app.AppContext;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.LibraryService.LibraryChanged;
import com.bybobylab.library.Playlist;
import com.bybobylab.library.Track;
import com.bybobylab.library.WebSearchService;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.music.MusicView.Route;
import com.bybobylab.ui.util.Fx;
import java.io.File;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;

/**
 * The MUSIC workspace: the library (all songs, albums, artists, genres, favourites, recent lists), the
 * playlists, and the player pages (queue, equalizer, lyrics, statistics) around a "now playing" strip with
 * waveform seek bar and spectrum; plus the track inspector, the mini-player and the music keyboard shortcuts.
 *
 * <p>The constructor - called once from the module on the JavaFX thread - registers the player's
 * {@link TransportController}, the mini-player and the shortcuts with the shell and starts following the
 * services; the screen itself is built on the first call of {@link #content()}.
 */
public final class MusicWorkspace implements Workspace, MusicView.Host {
    private static final String LAST_VIEW_KEY = "music.lastView";

    private final MusicUi ui;
    private final MusicTransport transport;
    private final ImportController importer;
    private final TrackInspector inspector;
    private final Map<Route.Kind, MusicView> views = new EnumMap<>(Route.Kind.class);
    private final Set<LibraryChanged.Kind> pendingChanges = EnumSet.noneOf(LibraryChanged.Kind.class);
    private final Fx.Debouncer libraryRefresh = new Fx.Debouncer(140);
    private final Fx.Debouncer queueRefresh = new Fx.Debouncer(60);

    private BorderPane root;
    private StackPane viewHost;
    private MusicSidebar sidebar;
    private NowPlayingBar nowPlaying;
    private MiniPlayer miniPlayer;
    private final Label title = Controls.title(""), subtitle = new Label();
    private final TextField search = new TextField();
    private final Label webOfferText = new Label();
    private final Fx.Debouncer webSearchPause = new Fx.Debouncer(1800);
    private HBox webOffer;
    private String searchedByItself = "";
    private MusicView activeView;
    private boolean missingFilesChecked;

    public MusicWorkspace(AppContext context) {
        ui = new MusicUi(context);
        importer = new ImportController(ui);
        inspector = new TrackInspector(ui);
        transport = new MusicTransport(ui, () -> activeView == null ? List.<Track>of() : activeView.playableTracks());
        context.register(TransportController.class, transport);
        ui.shell.setMiniPlayerProvider(this::toggleMiniPlayer);
        registerShortcuts();

        // the services report on whatever thread caused the change: everything below hops to the JavaFX thread
        context.events().subscribe(LibraryChanged.class, Fx.onFx(this::libraryChanged));
        ui.playback.addTrackListener(track -> Fx.run(this::playbackTrackChanged));
        ui.playback.addQueueListener(() -> Fx.run(() -> queueRefresh.request(this::playbackQueueChanged)));
        ui.playback.addStateListener(() -> Fx.run(this::playbackStateChanged));
        ui.settings.addListener((key, value) -> {
            if (SettingKeys.UI_VISUALIZER.equals(key)) Fx.run(() -> {
                if (nowPlaying != null) nowPlaying.applyVisualizerSetting();
            });
        });
    }

    // ------------------------------------------------------------------ Workspace
    @Override public String id() { return "music"; }

    @Override public String title() { return "MUSIC"; }

    @Override public String iconPath() { return Icons.MUSIC; }

    @Override public int order() { return 100; }

    @Override
    public Node content() {
        if (root == null) build();
        return root;
    }

    @Override public Node inspector() { return inspector; }

    @Override public TransportController transport() { return transport; }

    @Override
    public void onShown() {
        content();
        if (activeView != null) activeView.refresh();
        inspector.refresh();
        if (!missingFilesChecked) {  // once per session, quietly: files may have been moved while Byboby-lab was closed
            missingFilesChecked = true;
            ui.context.executors().io().execute(ui.library::detectMissingFiles);
        }
    }

    @Override
    public List<String> screenshotStates() {
        return List.of("albums", "album", "artists", "genres", "favorites", "recently-played", "search-not-found", "web-searches", "playlist", "queue", "equalizer", "lyrics", "statistics");
    }

    @Override
    public void showScreenshotState(String state) {
        content();
        switch (state) {
            case "albums" -> navigate(Route.of(Route.Kind.ALBUMS));
            case "album" -> {
                navigate(Route.of(Route.Kind.ALBUMS));
                ((AlbumsView) view(Route.Kind.ALBUMS)).openFirst();
            }
            case "artists" -> navigate(Route.of(Route.Kind.ARTISTS));
            case "genres" -> navigate(Route.of(Route.Kind.GENRES));
            case "favorites" -> navigate(Route.of(Route.Kind.FAVORITES));
            case "recently-played" -> navigate(Route.of(Route.Kind.RECENTLY_PLAYED));
            case "search-not-found" -> {   // the strip that offers the web; demo mode never opens the browser
                navigate(Route.of(Route.Kind.ALL_SONGS));
                search.setText("Master of Puppets");
            }
            case "web-searches" -> navigate(Route.of(Route.Kind.WEB_SEARCHES));
            case "playlist" -> {
                List<Playlist> playlists = sidebar.playlists();
                if (!playlists.isEmpty()) navigate(Route.playlist(playlists.get(0).id()));
            }
            case "queue" -> navigate(Route.of(Route.Kind.QUEUE));
            case "equalizer" -> navigate(Route.of(Route.Kind.EQUALIZER));
            case "lyrics" -> navigate(Route.of(Route.Kind.LYRICS));
            case "statistics" -> navigate(Route.of(Route.Kind.STATISTICS));
            default -> navigate(Route.of(Route.Kind.ALL_SONGS));
        }
    }

    // ------------------------------------------------------------------ MusicView.Host
    @Override public void selected(List<Track> tracks) { inspector.select(tracks); }

    @Override
    public void navigate(Route route) {
        content();
        MusicView view = view(route.kind());
        boolean sameView = view == activeView;
        activeView = view;
        if (!sameView) {
            viewHost.getChildren().setAll(view.node());
            title.textProperty().bind(view.titleProperty());
            subtitle.textProperty().bind(view.subtitleProperty());
            search.setDisable(!view.searchable());
            if (!search.getText().isEmpty()) search.clear();
            else view.setFilter("");
            inspector.select(List.of());
        }
        sidebar.select(route);
        if (view instanceof PlaylistView playlist) playlist.open(route.playlistId());
        else view.refresh();
        if (view instanceof AlbumsView albums && sameView) albums.showGrid();   // "Albums" again leads back from an album to the grid
        notifyPlayback();
        view.shown();
        if (route.kind() != Route.Kind.PLAYLIST) ui.settings.put(LAST_VIEW_KEY, route.kind().name());
    }

    // ------------------------------------------------------------------ construction
    private void build() {
        sidebar = new MusicSidebar(ui, this::navigate);
        nowPlaying = new NowPlayingBar(ui, this::toggleMiniPlayer);

        subtitle.getStyleClass().add("caption");
        title.setMinWidth(Region.USE_PREF_SIZE);   // in a narrow window the search field gives way, not the page title
        subtitle.setMinWidth(0);
        VBox titles = new VBox(0, title, subtitle);
        titles.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(titles, Priority.ALWAYS);

        search.setPromptText("Search the library, Enter for the web");
        search.setTooltip(new Tooltip("Typing filters this page by title, artist, album and genre.\n"
                + "Enter looks the text up on the web and remembers it under Web Searches."));
        search.getStyleClass().add("search-field");
        search.setPrefWidth(280);
        search.setMinWidth(90);
        search.textProperty().addListener((o, was, text) -> {
            if (activeView != null) activeView.setFilter(text);
            offerWebSearch();
        });
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                search.clear();
                viewHost.requestFocus();
            } else if (e.getCode() == KeyCode.ENTER) {
                searchWeb();
            }
        });

        Button webSearch = Controls.primaryButton("Search the web", Icons.SEARCH);
        webSearch.setOnAction(e -> searchWeb());
        Button webHistory = Controls.button("History", null);
        webHistory.setTooltip(new Tooltip("Show the earlier web searches"));
        webHistory.setOnAction(e -> navigate(Route.of(Route.Kind.WEB_SEARCHES)));
        for (Button b : new Button[] {webSearch, webHistory}) {
            b.setFocusTraversable(false);
            b.setMinWidth(Region.USE_PREF_SIZE);
        }
        webOfferText.setMinWidth(0);
        HBox.setHgrow(webOfferText, Priority.ALWAYS);
        webOfferText.setMaxWidth(Double.MAX_VALUE);
        webOffer = new HBox(12, Icons.of(Icons.SEARCH, 15), webOfferText, webSearch, webHistory);
        webOffer.getStyleClass().add("import-strip");
        webOffer.setAlignment(Pos.CENTER_LEFT);
        Fx.setShown(webOffer, false);

        MenuButton importMenu = new MenuButton("Import");
        importMenu.setGraphic(Icons.of(Icons.IMPORT, 14));
        importMenu.getStyleClass().add("import-menu");
        importMenu.setFocusTraversable(false);
        importMenu.setMinWidth(Region.USE_PREF_SIZE);
        importMenu.getItems().addAll(
                TrackActions.item("Import files...", Icons.MUSIC, importer::chooseFiles),
                TrackActions.item("Import folder...", Icons.FOLDER_OPEN, importer::chooseFolder),
                new SeparatorMenuItem(),
                TrackActions.item("Check for missing files", Icons.REFRESH, importer::checkMissingFiles),
                TrackActions.item("Remove missing tracks...", Icons.TRASH, importer::removeMissingTracks));

        HBox header = new HBox(12, titles, search, importMenu);
        header.getStyleClass().add("music-header");
        header.setAlignment(Pos.CENTER_LEFT);

        // The page area may become smaller than a page would like (minimum window size with a device banner
        // showing): pages then scroll or are clipped inside it, and never push the transport off the screen.
        viewHost = new StackPane();
        viewHost.getStyleClass().add("music-view-host");
        viewHost.setMinSize(0, 0);
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(viewHost.widthProperty());
        clip.heightProperty().bind(viewHost.heightProperty());
        viewHost.setClip(clip);
        VBox.setVgrow(viewHost, Priority.ALWAYS);
        VBox center = new VBox(header, importer.strip(), webOffer, viewHost);
        center.getStyleClass().add("music-center");
        center.setMinSize(0, 0);

        root = new BorderPane(center);
        root.setLeft(sidebar);
        root.setBottom(nowPlaying);
        root.getStyleClass().addAll("workspace", "music-workspace");
        root.setMinSize(0, 0);

        // audio files and folders dropped anywhere on the workspace are imported
        root.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles()) {
                e.acceptTransferModes(TransferMode.COPY);
                e.consume();
            }
        });
        root.setOnDragEntered(e -> {
            if (e.getDragboard().hasFiles() && !root.getStyleClass().contains("file-drop")) root.getStyleClass().add("file-drop");
        });
        root.setOnDragExited(e -> root.getStyleClass().remove("file-drop"));
        root.setOnDragDropped(e -> {
            boolean files = e.getDragboard().hasFiles();
            if (files) {
                List<Path> paths = e.getDragboard().getFiles().stream().map(File::toPath).toList();
                Platform.runLater(() -> importer.importPaths(paths));  // let the drop finish before any dialog can appear
            }
            e.setDropCompleted(files);
            e.consume();
        });

        Route.Kind start = Route.Kind.ALL_SONGS;
        try {
            start = Route.Kind.valueOf(ui.settings.getString(LAST_VIEW_KEY, start.name()));
        } catch (IllegalArgumentException unknown) {
            // an older or damaged setting: start with All Songs
        }
        navigate(Route.of(start == Route.Kind.PLAYLIST ? Route.Kind.ALL_SONGS : start));
    }

    // ------------------------------------------------------------------ searching the web
    /** Enter in the search field, or the button of the strip: looks the text up on the web now. */
    private void searchWeb() {
        String text = WebSearchService.normalize(search.getText());
        if (text.isEmpty()) return;
        webSearchPause.cancel();
        searchedByItself = text;   // the pause after typing must not search the same text a second time
        ui.searchWeb(text);
        offerWebSearch();
    }

    /**
     * Follows the search text. When it is not found - neither on the page nor anywhere in the library - a
     * strip offers to look it up on the web; with "Automatic" switched on (on the Web Searches page) that
     * happens by itself once the typing has paused, and only once per text.
     */
    private void offerWebSearch() {
        String text = WebSearchService.normalize(search.getText());
        boolean notFound = text.length() >= 3 && activeView != null && activeView.searchable() && activeView.matchCount() <= 0
                && ui.library.allTracks().stream().noneMatch(LibraryService.matcher(text));
        Fx.setShown(webOffer, notFound);
        if (!notFound) {
            webSearchPause.cancel();
            return;
        }
        String site = ui.webSearches.site().label();
        boolean done = text.equalsIgnoreCase(searchedByItself), automatic = ui.webSearches.automatic();
        // short on purpose: the text itself is in the search field right above
        webOfferText.setText("Not in your library.  " + (done ? "Searched on " + site + " in your browser."
                : automatic ? site + " opens in your browser when you stop typing." : "Press Enter to search " + site + "."));
        if (done || !automatic) {
            webSearchPause.cancel();
            return;
        }
        webSearchPause.request(() -> {
            // only if nothing changed in the meantime and the workspace is still on the screen
            if (!text.equals(WebSearchService.normalize(search.getText())) || root.getScene() == null || !ui.webSearches.automatic()) return;
            searchedByItself = text;
            ui.searchWeb(text);
            offerWebSearch();
        });
    }

    private MusicView view(Route.Kind kind) {
        return views.computeIfAbsent(kind, k -> switch (k) {
            case WEB_SEARCHES -> new WebSearchesView(ui);
            case ALL_SONGS -> new TrackListView(ui, this, "All Songs", ui.library::allTracks, emptyLibrary());
            case ALBUMS -> new AlbumsView(ui, this);
            case ARTISTS -> new GroupsView(ui, this, "Artists", "artist", ui.library::artists);
            case GENRES -> new GroupsView(ui, this, "Genres", "genre", ui.library::genres);
            case FAVORITES -> new TrackListView(ui, this, "Favorites", ui.library::favorites,
                    hint("No favourites yet.\nClick the heart next to a track to collect your favourites here."));
            case RECENTLY_PLAYED -> new TrackListView(ui, this, "Recently Played", () -> ui.library.recentlyPlayed(200),
                    hint("Nothing has been played yet.\nA track appears here once it has played for 30 seconds or half its length."));
            case RECENTLY_ADDED -> new TrackListView(ui, this, "Recently Added", () -> ui.library.recentlyAdded(200), hint("Nothing has been imported yet."));
            case PLAYLIST -> new PlaylistView(ui, this);
            case QUEUE -> new QueueView(ui, this);
            case EQUALIZER -> new EqualizerView(ui);
            case LYRICS -> new LyricsView(ui);
            case STATISTICS -> new StatisticsView(ui);
        });
    }

    private static Node hint(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add("placeholder-text");
        label.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        return label;
    }

    /** What the All Songs page shows while the library is empty: an invitation with the two import buttons. */
    private Node emptyLibrary() {
        Label headline = new Label("Your music library is empty");
        headline.getStyleClass().add("subtitle");
        Label text = Controls.caption("Import audio files or a whole folder - or simply drop them anywhere on this window.\n"
                + "MP3, WAV, FLAC, AIFF, AAC, M4A and OGG are supported. Your files stay where they are.");
        text.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        Button files = Controls.primaryButton("Import files...", Icons.MUSIC);
        files.setOnAction(e -> importer.chooseFiles());
        Button folder = Controls.button("Import folder...", Icons.FOLDER_OPEN);
        folder.setOnAction(e -> importer.chooseFolder());
        HBox buttons = new HBox(10, files, folder);
        buttons.setAlignment(Pos.CENTER);
        VBox box = new VBox(12, Icons.of(Icons.MUSIC, 44), headline, text, buttons);
        box.getChildren().get(0).getStyleClass().add("dim");
        box.setAlignment(Pos.CENTER);
        box.setMaxWidth(520);
        return box;
    }

    // ------------------------------------------------------------------ following the services
    private void libraryChanged(LibraryChanged change) {
        pendingChanges.add(change.kind());
        libraryRefresh.request(() -> {   // an import or a batch edit announces many changes: refresh once
            Set<LibraryChanged.Kind> kinds = EnumSet.copyOf(pendingChanges);
            pendingChanges.clear();
            if (root == null) return;
            if (kinds.contains(LibraryChanged.Kind.PLAYLISTS) || kinds.contains(LibraryChanged.Kind.TRACKS)) sidebar.refreshPlaylists();
            boolean onlyPlaylists = kinds.size() == 1 && kinds.contains(LibraryChanged.Kind.PLAYLISTS);
            if (activeView != null && (!onlyPlaylists || activeView instanceof PlaylistView)) activeView.refresh();
            inspector.refresh();
            nowPlaying.trackChanged();
        });
    }

    private void playbackTrackChanged() {
        if (root == null) return;
        nowPlaying.trackChanged();
        if (miniPlayer != null) miniPlayer.trackChanged();
        inspector.refresh();
        notifyPlayback();
        if (activeView instanceof LyricsView || activeView instanceof QueueView) activeView.refresh();
    }

    private void playbackQueueChanged() {
        if (root == null) return;
        if (activeView instanceof QueueView) activeView.refresh();
        nowPlaying.trackChanged();
        if (miniPlayer != null) miniPlayer.trackChanged();
    }

    private void playbackStateChanged() {
        if (root == null) return;
        nowPlaying.stateChanged();
        if (miniPlayer != null) miniPlayer.stateChanged();
        notifyPlayback();
    }

    private void notifyPlayback() {
        if (activeView != null) activeView.playbackChanged(ui.playback.current().map(Track::id).orElse(-1L), ui.playback.isPlaying());
    }

    // ------------------------------------------------------------------ mini-player and shortcuts
    private void toggleMiniPlayer() {
        if (miniPlayer == null) miniPlayer = new MiniPlayer(ui);
        miniPlayer.toggle();
    }

    private void open(Route.Kind kind) {
        ui.shell.show(id());
        navigate(Route.of(kind));
    }

    private void registerShortcuts() {
        KeyCombination.Modifier alt = KeyCombination.ALT_DOWN, shift = KeyCombination.SHIFT_DOWN, ctrl = KeyCombination.CONTROL_DOWN;
        ui.shell.registerShortcut("music.search", "Music: search the library", new KeyCodeCombination(KeyCode.F, ctrl), () -> {
            ui.shell.show(id());
            if (activeView != null && !activeView.searchable()) navigate(Route.of(Route.Kind.ALL_SONGS));
            search.requestFocus();
            search.selectAll();
        });
        ui.shell.registerShortcut("music.importFiles", "Music: import files", new KeyCodeCombination(KeyCode.I, alt), () -> {
            ui.shell.show(id());
            importer.chooseFiles();
        });
        ui.shell.registerShortcut("music.importFolder", "Music: import a folder", new KeyCodeCombination(KeyCode.I, alt, shift), () -> {
            ui.shell.show(id());
            importer.chooseFolder();
        });
        ui.shell.registerShortcut("music.volumeUp", "Music: volume up", new KeyCodeCombination(KeyCode.UP, alt), () -> ui.playback.setVolume(ui.playback.volume() + 0.05));
        ui.shell.registerShortcut("music.volumeDown", "Music: volume down", new KeyCodeCombination(KeyCode.DOWN, alt), () -> ui.playback.setVolume(ui.playback.volume() - 0.05));
        ui.shell.registerShortcut("music.seekForward", "Music: forward 10 seconds", new KeyCodeCombination(KeyCode.RIGHT, alt),
                () -> ui.playback.seek(ui.playback.position() + 10));
        ui.shell.registerShortcut("music.seekBack", "Music: back 10 seconds", new KeyCodeCombination(KeyCode.LEFT, alt),
                () -> ui.playback.seek(ui.playback.position() - 10));
        ui.shell.registerShortcut("music.shuffle", "Music: shuffle on / off", new KeyCodeCombination(KeyCode.S, alt), () -> {
            ui.playback.setShuffle(!ui.playback.shuffle());
            ui.shell.info(ui.playback.shuffle() ? "Shuffle on" : "Shuffle off");
        });
        ui.shell.registerShortcut("music.repeat", "Music: repeat off / all / one", new KeyCodeCombination(KeyCode.R, alt), () -> {
            ui.playback.setRepeat(ui.playback.repeat().next());
            ui.shell.info(switch (ui.playback.repeat()) {
                case OFF -> "Repeat off";
                case ALL -> "Repeat the whole queue";
                case ONE -> "Repeat this track";
            });
        });
        ui.shell.registerShortcut("music.favorite", "Music: favourite the current track", new KeyCodeCombination(KeyCode.L, alt),
                () -> ui.playback.current().ifPresent(ui.actions::toggleFavorite));
        ui.shell.registerShortcut("music.queue", "Music: show the queue", new KeyCodeCombination(KeyCode.Q, alt), () -> open(Route.Kind.QUEUE));
        ui.shell.registerShortcut("music.equalizer", "Music: show the equalizer", new KeyCodeCombination(KeyCode.E, alt), () -> open(Route.Kind.EQUALIZER));
        ui.shell.registerShortcut("music.lyrics", "Music: show the lyrics", new KeyCodeCombination(KeyCode.Y, alt), () -> open(Route.Kind.LYRICS));
        ui.shell.registerShortcut("music.locate", "Music: show the current track in the library", new KeyCodeCombination(KeyCode.P, alt), () -> {
            open(Route.Kind.ALL_SONGS);
            ui.playback.current().ifPresent(t -> ((TrackListView) view(Route.Kind.ALL_SONGS)).reveal(t.id()));
        });
    }

}
