package com.bybobylab.library;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.playback.EqualizerService;
import com.bybobylab.playback.HistoryService;
import com.bybobylab.playback.PlaybackService;
import com.bybobylab.playback.QueueStore;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.testutil.TestAudio;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Headless music services on a private database for tests: a {@link NullAudioEngine}, synchronous settings,
 * and playback wired with direct executors so that every command has taken effect when it returns.
 */
public final class MusicFixture implements AutoCloseable {
    public final Path home;
    public final Database db;
    public final NullAudioEngine engine = new NullAudioEngine("test engine");
    public final EventBus events = new EventBus();
    public final SettingsService settings;
    public final ExecutorService io = Executors.newSingleThreadExecutor();
    public final LibraryService library;
    public final PlaylistService playlists;
    public final HistoryService history;
    public final QueueStore queueStore;
    /** The time used for history entries made by {@link #playback}; tests may move it. */
    public final AtomicLong now = new AtomicLong(1_700_000_000_000L);
    /** Messages the playback service wanted the user to see. */
    public final List<String> messages = new ArrayList<>();
    private final Map<PlaybackService, Runnable> subscriptions = new IdentityHashMap<>();

    public MusicFixture(Path home) {
        this.home = home;
        db = new Database(home.resolve("test.db"));
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(LibrarySchema.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        library = new LibraryService(db, engine, home.resolve("artwork"), io, events);
        playlists = new PlaylistService(db, library);
        history = new HistoryService(db, library);
        queueStore = new QueueStore(db);
    }

    /** A playback service that believes an output device is running. */
    public PlaybackService playback() { return playback(() -> ""); }

    public PlaybackService playback(Supplier<String> outputProblem) {
        PlaybackService playback = new PlaybackService(engine, library, history, queueStore, settings, Runnable::run, Runnable::run, outputProblem, now::get);
        playback.addMessageListener(messages::add);
        subscriptions.put(playback, events.subscribe(LibraryService.LibraryChanged.class, e -> {
            if (e.kind() != LibraryService.LibraryChanged.Kind.PLAYLISTS) playback.libraryChanged();
        }));
        return playback;
    }

    /** Shuts a playback service down as the module does when the application closes. */
    public void shutDown(PlaybackService playback) {
        Runnable subscription = subscriptions.remove(playback);
        if (subscription != null) subscription.run();
        playback.close();
    }

    public EqualizerService equalizer(AudioEngine engineToUse) { return new EqualizerService(engineToUse, settings, db); }

    /** Lets one frame of the "display clock" pass. */
    public void tick(PlaybackService playback) { playback.tick(engine.musicState()); }

    /** Plays {@code seconds} of the current track in small steps, ticking the service like the interface would. */
    public void listen(PlaybackService playback, double seconds) {
        double left = seconds;
        while (left > 1e-9) {
            double step = Math.min(0.5, left);
            engine.simulateMusicAdvance(step);
            tick(playback);
            left -= step;
        }
    }

    /** Lets the engine reach the end of the current file (gapless hand-over or ENDED) and ticks. */
    public void finishTrack(PlaybackService playback) {
        engine.simulateMusicAdvance(engine.musicState().duration() - engine.musicState().position() - 0.1);
        tick(playback);
        engine.simulateTrackEnd();
        tick(playback);
    }

    /** Writes a tone file without tags below the fixture's music folder. */
    public Path tone(String relativePath) throws IOException { return TestAudio.writeTone(home.resolve("music").resolve(relativePath)); }

    /** Writes a tone file and tags it with jaudiotagger. */
    public Path taggedTone(String relativePath, String title, String artist, String album, String genre, int number, int year) throws IOException {
        Path file = tone(relativePath);
        MetadataWriter.Result result = MetadataWriter.write(file, new TrackTags(title, artist, album, "", genre, number, year));
        if (!result.written()) throw new IOException("Could not tag " + file + ": " + result.problem());
        return file;
    }

    public ImportJob.Result importPaths(Path... paths) {
        try {
            return library.importPaths(List.of(paths)).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Import failed", e);
        }
    }

    /** Creates and imports {@code count} tagged tracks "Song 1".."Song n" by "Band" on "Album"; returns them in track order. */
    public List<Track> songs(int count) throws IOException { return songs(count, 1.0); }

    /** As {@link #songs(int)}, with files of the given length (the engine is told to simulate the same duration). */
    public List<Track> songs(int count, double seconds) throws IOException {
        for (int i = 1; i <= count; i++) {
            Path file = home.resolve("music").resolve("band/album/" + String.format("%02d", i) + ".wav");
            TestAudio.writeSineWav(file, 220.0 + 20 * i, 0.3, seconds, 8000, 1);
            MetadataWriter.Result result = MetadataWriter.write(file, new TrackTags("Song " + i, "Band", "Album", "", "Rock", i, 2020));
            if (!result.written()) throw new IOException("Could not tag " + file + ": " + result.problem());
        }
        if (seconds != 1.0) engine.setSimulatedDuration(seconds);
        importPaths(home.resolve("music").resolve("band"));
        return library.allTracks().stream().filter(t -> t.album().equals("Album")).toList();
    }

    public Path musicFolder() throws IOException { return Files.createDirectories(home.resolve("music")); }

    /**
     * An engine that behaves like {@code delegate}, except that calls of the method named {@code method} are shown
     * to {@code handler} first: when the handler returns a value, that is the call's result; when it returns null
     * the call continues to the delegate. (The {@code NullAudioEngine} records call names but not arguments.)
     */
    public static AudioEngine intercept(AudioEngine delegate, String method, Function<Object[], Object> handler) {
        return (AudioEngine) Proxy.newProxyInstance(AudioEngine.class.getClassLoader(), new Class<?>[] {AudioEngine.class}, (proxy, called, args) -> {
            if (called.getName().equals(method)) {
                Object result = handler.apply(args);
                if (result != null) return result;
            }
            return called.invoke(delegate, args);
        });
    }

    @Override
    public void close() {
        io.shutdown();
        try {
            io.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        db.close();
    }
}
