package com.bybobylab.ui.music;

import com.bybobylab.app.AppContext;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.PlaylistService;
import com.bybobylab.library.WebSearchService;
import com.bybobylab.playback.EqualizerService;
import com.bybobylab.playback.HistoryService;
import com.bybobylab.playback.PlaybackService;
import com.bybobylab.playback.WaveformCache;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.awt.Desktop;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * What every part of the MUSIC workspace needs: the music services, the shell, the display clock, the cover
 * image cache and the shared track actions - gathered once so the views take a single constructor argument.
 * Also holds the workspace's text formatting helpers.
 */
final class MusicUi {
    private static final Logger LOG = Logger.getLogger(MusicUi.class.getName());
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    final AppContext context;
    final LibraryService library;
    final PlaylistService playlists;
    final PlaybackService playback;
    final HistoryService history;
    final EqualizerService equalizer;
    final WaveformCache waveforms;
    final WebSearchService webSearches;
    final SettingsService settings;
    final Shell shell;
    final UiClock clock;
    final ArtworkImages artwork;
    final TrackActions actions;

    MusicUi(AppContext context) {
        this.context = context;
        this.library = context.get(LibraryService.class);
        this.playlists = context.get(PlaylistService.class);
        this.playback = context.get(PlaybackService.class);
        this.history = context.get(HistoryService.class);
        this.equalizer = context.get(EqualizerService.class);
        this.waveforms = context.get(WaveformCache.class);
        this.webSearches = context.get(WebSearchService.class);
        this.settings = context.settings();
        this.shell = context.get(Shell.class);
        this.clock = context.get(UiClock.class);
        this.artwork = new ArtworkImages(context.paths().artworkCache());
        this.actions = new TrackActions(this);
    }

    /** Runs {@code work} on the I/O pool and hands its result to {@code onFx} on the JavaFX thread; failures become an error toast. */
    <T> void background(Callable<T> work, Consumer<T> onFx) {
        Fx.then(context.executors().onIo(work), onFx, error -> {
            LOG.log(Level.WARNING, "Background work of the music workspace failed", error);
            shell.error(error.getMessage() == null ? error.toString() : error.getMessage());
        });
    }

    /** Runs a change on the I/O pool; when it throws an {@link IllegalArgumentException} its message is shown as is. */
    void change(Runnable work) {
        background(() -> {
            work.run();
            return Boolean.TRUE;
        }, done -> { });
    }

    /** Looks {@code query} up on the chosen site: remembers it in the history and shows the result page in the user's browser. */
    void searchWeb(String query) { searchWeb(query, webSearches.site()); }

    void searchWeb(String query, WebSearchService.Site site) {
        String text = WebSearchService.normalize(query);
        if (text.isEmpty()) return;
        background(() -> {
            webSearches.record(text, System.currentTimeMillis());
            // demo mode exists for automated screenshots: it must never open windows of other programs
            if (!AppContext.demoMode()) Desktop.getDesktop().browse(URI.create(WebSearchService.url(site, text)));
            return text;
        }, searched -> shell.info("Searching " + site.label() + " for \"" + searched + "\" in your browser"));
    }

    // ------------------------------------------------------------------ formatting
    /** "1 song" / "12 songs". */
    static String count(int n, String singular) { return n + " " + singular + (n == 1 ? "" : "s"); }

    /** A total playing time in words: "48 min", "3 h 05 min". */
    static String longDuration(double seconds) {
        long minutes = Math.round(seconds / 60.0);
        if (minutes < 1) return Math.round(seconds) + " s";
        if (minutes < 60) return minutes + " min";
        return String.format(Locale.ROOT, "%d h %02d min", minutes / 60, minutes % 60);
    }

    /** "12 songs · 48 min". */
    static String summary(int tracks, double seconds) { return count(tracks, "song") + "  ·  " + longDuration(seconds); }

    static String date(long epochMillis) {
        return epochMillis <= 0 ? "never" : DATE.format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()));
    }

    static String fileSize(long bytes) {
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
