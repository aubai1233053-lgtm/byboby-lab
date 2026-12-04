package com.bybobylab.library;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.database.Migration;
import com.bybobylab.playback.EqualizerService;
import com.bybobylab.playback.HistoryService;
import com.bybobylab.playback.PlaybackService;
import com.bybobylab.playback.QueueStore;
import com.bybobylab.playback.WaveformCache;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.music.MusicWorkspace;
import java.util.ArrayList;
import java.util.List;

/**
 * The music module: library, playlists, playback, equalizer and the MUSIC workspace.
 *
 * <p>Services registered in the context: {@link LibraryService}, {@link PlaylistService},
 * {@link HistoryService}, {@link EqualizerService}, {@link WaveformCache}, {@link PlaybackService} and
 * {@link WebSearchService};
 * {@code createWorkspaces} additionally registers the player's {@code TransportController}.
 */
public final class LibraryModule implements Module {
    /** Shown when the user tries to play while nothing can be heard. */
    public static final String NO_OUTPUT_DEVICE = "No audio output device is running, so nothing can be played. Choose an output device in Settings > Audio.";

    private final List<Runnable> subscriptions = new ArrayList<>();
    private PlaybackService playback;
    private EqualizerService equalizer;

    @Override public String id() { return "music"; }

    @Override public List<Migration> migrations() { return LibrarySchema.MIGRATIONS; }

    @Override
    public void start(AppContext context) {
        LibraryService library = new LibraryService(context.database(), context.engine(), context.paths().artworkCache(), context.executors().io(), context.events());
        PlaylistService playlists = new PlaylistService(context.database(), library);
        HistoryService history = new HistoryService(context.database(), library);
        QueueStore queueStore = new QueueStore(context.database());
        equalizer = new EqualizerService(context.engine(), context.settings(), context.database());
        WaveformCache waveforms = new WaveformCache(context.engine(), context.paths().peaksCache(), context.executors().io());
        WebSearchService webSearches = new WebSearchService(context.database(), context.settings());

        if (AppContext.demoMode() && library.size() == 0) {
            DemoContent.seed(context.paths().home().resolve("demo-music"), library, playlists, history, queueStore);
            long now = System.currentTimeMillis(), hour = 60L * 60 * 1000;
            webSearches.record("Radiohead Street Spirit live", now - 50 * hour);
            webSearches.record("Deftones Change (In the House of Flies)", now - 27 * hour);
            webSearches.record("Metallica Master of Puppets", now - 26 * hour);
            webSearches.record("Metallica Master of Puppets", now - 2 * hour);
            equalizer.applyPreset("Rock");  // so that the demo's equalizer page shows a curve in use
            equalizer.setEnabled(true);
        }

        playback = new PlaybackService(context.engine(), library, history, queueStore, context.settings(), context.executors().audioControl(),
                context.executors().database(), () -> outputProblem(context));
        equalizer.sendToEngine();
        if (context.settings().getBoolean(SettingKeys.PLAYBACK_RESUME, true)) playback.restoreSavedQueue();

        context.register(LibraryService.class, library);
        context.register(PlaylistService.class, playlists);
        context.register(HistoryService.class, history);
        context.register(EqualizerService.class, equalizer);
        context.register(WaveformCache.class, waveforms);
        context.register(PlaybackService.class, playback);
        context.register(WebSearchService.class, webSearches);

        // the engine only keeps what it was last told: repeat it whenever a device has been opened
        subscriptions.add(context.events().subscribe(AudioDeviceService.EngineStarted.class, e -> {
            playback.resendToEngine();
            equalizer.sendToEngine();
        }));
        subscriptions.add(context.events().subscribe(LibraryService.LibraryChanged.class, e -> {
            if (e.kind() != LibraryService.LibraryChanged.Kind.PLAYLISTS) playback.libraryChanged();
        }));
    }

    private static String outputProblem(AppContext context) {
        if (!context.engine().isAvailable()) return "The audio engine is not available, so nothing can be played: " + context.engine().unavailableReason();
        return context.devices().status().running() ? "" : NO_OUTPUT_DEVICE;
    }

    @Override
    public List<Workspace> createWorkspaces(AppContext context) { return List.of(new MusicWorkspace(context)); }

    @Override
    public void stop() {
        subscriptions.forEach(Runnable::run);
        subscriptions.clear();
        if (playback != null) playback.close();
        if (equalizer != null) equalizer.close();
    }
}
