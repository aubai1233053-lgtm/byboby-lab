package com.bybobylab.library;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The music library: which audio files it contains and what is known about them.
 *
 * <p>All tracks are held in an immutable in-memory snapshot that is replaced after every change, so queries
 * ({@link #allTracks()}, {@link #search}, {@link #albums()} ...) never touch the database and may be called
 * from any thread, including the JavaFX thread. Operations that read or write files ({@link #importPaths},
 * {@link #editTags}, {@link #detectMissingFiles()}, {@link #lyrics}) block and belong on a worker thread;
 * imports schedule themselves on the I/O executor.
 *
 * <p>After a change a {@link LibraryChanged} event is published on the application's {@link EventBus}
 * (on whichever thread made the change).
 */
public final class LibraryService {
    private static final Logger LOG = Logger.getLogger(LibraryService.class.getName());
    private static final int IMPORT_BATCH = 40;
    private static final long IMPORT_REFRESH_MILLIS = 1500;

    /** Published after the library changed; {@code kind} says what to refresh. */
    public record LibraryChanged(Kind kind) {
        public enum Kind {
            /** Tracks were added, removed or edited, or their missing-file state changed. */
            TRACKS,
            /** A favourite was set or cleared. */
            FAVORITES,
            /** A play was recorded (play counts, recently played, statistics). */
            PLAYS,
            /** A playlist was created, renamed, deleted or its contents changed. */
            PLAYLISTS
        }
    }

    /**
     * Outcome of {@link #editTags}.
     *
     * @param track the track as now stored in the library
     * @param file  whether the tags could also be written into the audio file
     */
    public record EditResult(Track track, MetadataWriter.Result file) {}

    private record Snapshot(List<Track> tracks, Map<Long, Track> byId, Map<String, Track> byPath) {
        static final Snapshot EMPTY = new Snapshot(List.of(), Map.of(), Map.of());
    }

    /** Library order: artist, album, track number, title. */
    public static final Comparator<Track> LIBRARY_ORDER = Comparator.comparing(Track::displayArtist, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Track::displayAlbum, String.CASE_INSENSITIVE_ORDER).thenComparingInt(Track::trackNumber)
            .thenComparing(Track::title, String.CASE_INSENSITIVE_ORDER).thenComparingLong(Track::id);

    private static final Comparator<Track> ALBUM_ORDER = Comparator.comparing(Track::displayAlbum, String.CASE_INSENSITIVE_ORDER)
            .thenComparingInt(Track::trackNumber).thenComparing(Track::title, String.CASE_INSENSITIVE_ORDER).thenComparingLong(Track::id);

    private final Database db;
    private final TrackStore store;
    private final MetadataReader reader;
    private final ArtworkCache artwork;
    private final ExecutorService io;
    private final EventBus events;
    private final Object writeLock = new Object();
    private volatile Snapshot snapshot = Snapshot.EMPTY;

    /**
     * @param artworkDirectory where extracted cover images are cached
     * @param io               worker pool that runs imports
     */
    public LibraryService(Database db, AudioEngine engine, Path artworkDirectory, ExecutorService io, EventBus events) {
        this.db = db;
        this.store = new TrackStore(db);
        this.reader = new MetadataReader(engine);
        this.artwork = new ArtworkCache(artworkDirectory);
        this.io = io;
        this.events = events;
        reload();
    }

    // ------------------------------------------------------------------ queries (in memory, any thread)
    /** Every track, in library order (artist, album, track number, title). */
    public List<Track> allTracks() { return snapshot.tracks; }

    public int size() { return snapshot.tracks.size(); }

    public Optional<Track> track(long id) { return Optional.ofNullable(snapshot.byId.get(id)); }

    public Optional<Track> trackByPath(Path path) {
        return path == null ? Optional.empty() : Optional.ofNullable(snapshot.byPath.get(pathKey(path)));
    }

    /**
     * Tracks whose title, artist, album, album artist or genre contain every word of {@code query}
     * (case-insensitive). A blank query returns all tracks.
     */
    public List<Track> search(String query) { return filter(snapshot.tracks, query); }

    /** Applies the {@link #search} rule to any list of tracks, keeping its order. */
    public static List<Track> filter(List<Track> tracks, String query) {
        if (query == null || query.isBlank()) return tracks;
        Predicate<Track> matches = matcher(query);
        List<Track> found = new ArrayList<>();
        for (Track t : tracks) if (matches.test(t)) found.add(t);
        return found;
    }

    /** The {@link #search} rule as a predicate: every word of {@code query} occurs in one of the track's text tags. */
    public static Predicate<Track> matcher(String query) {
        if (query == null || query.isBlank()) return t -> true;
        String[] words = query.toLowerCase(Locale.ROOT).strip().split("\\s+");
        return t -> {
            String haystack = (t.title() + '\n' + t.artist() + '\n' + t.album() + '\n' + t.albumArtist() + '\n' + t.genre()).toLowerCase(Locale.ROOT);
            for (String word : words) if (!haystack.contains(word)) return false;
            return true;
        };
    }

    /** All albums, ordered by title. */
    public List<Album> albums() {
        Map<String, List<Track>> groups = new LinkedHashMap<>();
        for (Track t : snapshot.tracks) {
            String key = t.albumArtistOrArtist().toLowerCase(Locale.ROOT) + '\u0000' + t.displayAlbum().toLowerCase(Locale.ROOT);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
        }
        List<Album> albums = new ArrayList<>(groups.size());
        for (List<Track> tracks : groups.values()) {
            tracks.sort(ALBUM_ORDER);
            Track first = tracks.get(0);
            int year = 0;
            double seconds = 0;
            for (Track t : tracks) {
                year = Math.max(year, t.year());
                seconds += t.durationSeconds();
            }
            albums.add(new Album(first.displayAlbum(), first.albumArtistOrArtist(), year, seconds, firstArtwork(tracks), tracks));
        }
        albums.sort(Comparator.comparing(Album::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Album::artist, String.CASE_INSENSITIVE_ORDER));
        return albums;
    }

    /** All artists with their tracks, ordered by name. */
    public List<TrackGroup> artists() { return groups(Track::displayArtist); }

    /** All genres with their tracks, ordered by name. */
    public List<TrackGroup> genres() { return groups(Track::displayGenre); }

    private List<TrackGroup> groups(Function<Track, String> name) {
        Map<String, List<Track>> byName = new LinkedHashMap<>();
        Map<String, String> display = new HashMap<>();
        for (Track t : snapshot.tracks) {
            String key = name.apply(t).toLowerCase(Locale.ROOT);
            // names differing only in case are one group; show the spelling that sorts first ("Beta" before "beta")
            display.merge(key, name.apply(t), (a, b) -> a.compareTo(b) <= 0 ? a : b);
            byName.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
        }
        List<TrackGroup> groups = new ArrayList<>(byName.size());
        for (Map.Entry<String, List<Track>> e : byName.entrySet()) {
            List<Track> tracks = e.getValue();
            tracks.sort(ALBUM_ORDER);
            Set<String> albums = new LinkedHashSet<>();
            double seconds = 0;
            for (Track t : tracks) {
                albums.add(t.displayAlbum().toLowerCase(Locale.ROOT));
                seconds += t.durationSeconds();
            }
            groups.add(new TrackGroup(display.get(e.getKey()), albums.size(), seconds, firstArtwork(tracks), tracks));
        }
        groups.sort(Comparator.comparing(TrackGroup::name, String.CASE_INSENSITIVE_ORDER));
        return groups;
    }

    private static String firstArtwork(List<Track> tracks) {
        for (Track t : tracks) if (!t.artworkKey().isEmpty()) return t.artworkKey();
        return "";
    }

    /** Favourite tracks in library order. */
    public List<Track> favorites() { return snapshot.tracks.stream().filter(Track::favorite).toList(); }

    /** The most recently imported tracks, newest first. */
    public List<Track> recentlyAdded(int limit) {
        return snapshot.tracks.stream().sorted(Comparator.comparingLong(Track::addedAt).thenComparingLong(Track::id).reversed()).limit(limit).toList();
    }

    /** Tracks that have been played, most recently played first. */
    public List<Track> recentlyPlayed(int limit) {
        return snapshot.tracks.stream().filter(t -> t.lastPlayedAt() > 0).sorted(Comparator.comparingLong(Track::lastPlayedAt).reversed()).limit(limit).toList();
    }

    /** Tracks whose file was not found by the last check. */
    public List<Track> missingTracks() { return snapshot.tracks.stream().filter(Track::missing).toList(); }

    /** The cached cover image of a track, if it has one. */
    public Optional<Path> artworkFile(Track track) { return track == null ? Optional.empty() : artwork.file(track.artworkKey()); }

    /** The cached cover image for an artwork key, if it exists. */
    public Optional<Path> artworkFile(String artworkKey) { return artwork.file(artworkKey); }

    // ------------------------------------------------------------------ import
    /**
     * Imports audio files and, recursively, the audio files of folders. Runs on the I/O executor. Files already
     * in the library (same path) are updated when the file changed and left alone otherwise - never duplicated.
     */
    public CompletableFuture<ImportJob.Result> importPaths(List<Path> filesOrFolders) { return startImport(filesOrFolders, null).future(); }

    /**
     * Like {@link #importPaths}, with progress reports and cancellation.
     *
     * @param progress called from the import thread; may be null
     */
    public ImportJob startImport(List<Path> filesOrFolders, Consumer<ImportJob.Progress> progress) {
        ImportJob job = new ImportJob();
        List<Path> roots = List.copyOf(filesOrFolders);
        Consumer<ImportJob.Progress> report = progress == null ? p -> { } : progress;
        AppExecutors.submit(io, () -> runImport(roots, report, job)).whenComplete((result, error) -> {
            if (error != null) job.future().completeExceptionally(error);
            else job.future().complete(result);
        });
        return job;
    }

    /** One file read and waiting to be stored. */
    private record Pending(Path file, TrackMetadata metadata, String artworkKey, long size, long modified) {}

    private ImportJob.Result runImport(List<Path> roots, Consumer<ImportJob.Progress> report, ImportJob job) {
        List<String> errors = new ArrayList<>();
        List<Path> files = collectFiles(roots, errors, report, job);
        int rejected = errors.size();
        Map<String, TrackStore.FileStamp> stamps = store.fileStamps();
        Snapshot before = snapshot;

        int[] counts = new int[2];  // added, updated
        int unchanged = 0, failed = 0, done = 0;
        List<Long> ids = new ArrayList<>();
        List<Pending> batch = new ArrayList<>();
        Map<Long, Boolean> found = new HashMap<>();
        long lastRefresh = System.currentTimeMillis();
        for (Path file : files) {
            if (job.isCancelled()) break;
            report.accept(new ImportJob.Progress(ImportJob.Phase.READING, done, files.size(), String.valueOf(file.getFileName())));
            try {
                long size = Files.size(file), modified = Files.getLastModifiedTime(file).toMillis();
                TrackStore.FileStamp stamp = stamps.get(pathKey(file));
                if (stamp != null && stamp.size() == size && stamp.modified() == modified) {
                    unchanged++;
                    Track known = before.byId.get(stamp.id());
                    if (known != null && known.missing()) found.put(stamp.id(), false);
                } else {
                    TrackMetadata metadata = reader.read(file);
                    String albumKey = ArtworkCache.albumKey(metadata.tags(), file);
                    String image = metadata.hasArtwork() ? artwork.store(albumKey, metadata.artwork()) : "";
                    if (image.isEmpty()) image = artwork.storeFolderImage(albumKey, file);
                    batch.add(new Pending(file, metadata, image, size, modified));
                }
            } catch (IOException | RuntimeException e) {
                failed++;
                errors.add(e.getMessage() == null ? file + ": " + e.getClass().getSimpleName() : e.getMessage());
                LOG.log(Level.FINE, "Import failed for " + file, e);
            }
            done++;
            if (batch.size() >= IMPORT_BATCH) {
                storeBatch(batch, counts, ids);
                if (System.currentTimeMillis() - lastRefresh >= IMPORT_REFRESH_MILLIS) {  // let the interface fill in while a large import runs
                    reload();
                    publish(LibraryChanged.Kind.TRACKS);
                    lastRefresh = System.currentTimeMillis();
                }
            }
        }
        storeBatch(batch, counts, ids);
        store.setMissing(found);
        reload();
        publish(LibraryChanged.Kind.TRACKS);
        ImportJob.Result result = new ImportJob.Result(counts[0], counts[1], unchanged, failed + rejected, job.isCancelled(), errors, ids);
        report.accept(new ImportJob.Progress(ImportJob.Phase.FINISHED, done, files.size(), ""));
        LOG.info(() -> "Import finished: " + result.summary());
        return result;
    }

    private void storeBatch(List<Pending> batch, int[] counts, List<Long> ids) {
        if (batch.isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized (writeLock) {
            db.write(c -> {
                for (Pending p : batch) {
                    TrackStore.Upserted u = store.upsert(c, p.file(), p.metadata().tags(), p.metadata().durationSeconds(), p.artworkKey(), p.size(), p.modified(), now);
                    counts[u.inserted() ? 0 : 1]++;
                    ids.add(u.id());
                }
            });
        }
        batch.clear();
    }

    /** Expands folders into the supported audio files below them; rejects unsupported and missing files with a message. */
    private List<Path> collectFiles(List<Path> roots, List<String> errors, Consumer<ImportJob.Progress> report, ImportJob job) {
        Set<Path> files = new LinkedHashSet<>();
        for (Path root : roots) {
            if (job.isCancelled()) break;
            if (Files.isDirectory(root)) {
                try {
                    Files.walkFileTree(root, new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (job.isCancelled()) return FileVisitResult.TERMINATE;
                            if (attrs.isRegularFile() && MetadataReader.isSupported(file)) {
                                files.add(file.toAbsolutePath().normalize());
                                if (files.size() % 25 == 0) report.accept(new ImportJob.Progress(ImportJob.Phase.SCANNING, files.size(), 0, ""));
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException e) {
                            return FileVisitResult.CONTINUE;  // unreadable sub-folder: skip it, keep scanning
                        }
                    });
                } catch (IOException e) {
                    errors.add("Could not scan " + root + ": " + e.getMessage());
                }
            } else if (!Files.isRegularFile(root)) {
                errors.add("File not found: " + root);
            } else if (!MetadataReader.isSupported(root)) {
                errors.add("Unsupported file type: " + root.getFileName());
            } else {
                files.add(root.toAbsolutePath().normalize());
            }
        }
        report.accept(new ImportJob.Progress(ImportJob.Phase.SCANNING, files.size(), 0, ""));
        return new ArrayList<>(files);
    }

    // ------------------------------------------------------------------ changes
    /** Marks or unmarks a favourite. */
    public void setFavorite(long trackId, boolean favorite) {
        synchronized (writeLock) {
            Track t = snapshot.byId.get(trackId);
            if (t == null || t.favorite() == favorite) return;
            store.setFavorite(trackId, favorite, System.currentTimeMillis());
            refreshOne(trackId);
        }
        publish(LibraryChanged.Kind.FAVORITES);
    }

    /**
     * Changes the tags of a track: writes them into the audio file where the format allows it and always stores
     * them in the library. Blocking (file I/O). A blank title is replaced by the file name.
     *
     * @throws IllegalArgumentException when the track is not in the library
     */
    public EditResult editTags(long trackId, TrackTags tags) {
        Track current = track(trackId).orElseThrow(() -> new IllegalArgumentException("Track " + trackId + " is not in the library"));
        TrackTags clean = tags.title().isBlank() ? tags.withTitle(FileNameParser.parse(current.path()).title()) : tags;
        MetadataWriter.Result written = MetadataWriter.write(current.path(), clean);
        long size = 0, modified = 0;
        try {
            if (Files.isRegularFile(current.path())) {
                size = Files.size(current.path());
                modified = Files.getLastModifiedTime(current.path()).toMillis();
            }
        } catch (IOException e) {
            LOG.fine(() -> "Could not stat " + current.path() + ": " + e.getMessage());
        }
        Track updated;
        synchronized (writeLock) {
            store.updateTags(trackId, clean, size, modified);
            updated = refreshOne(trackId);
        }
        publish(LibraryChanged.Kind.TRACKS);
        return new EditResult(updated, written);
    }

    /** Removes tracks from the library (and from playlists, favourites, history and the queue). The files stay on disk. */
    public void removeTracks(Collection<Long> trackIds) {
        if (trackIds.isEmpty()) return;
        synchronized (writeLock) {
            store.delete(trackIds);
            reload();
        }
        publish(LibraryChanged.Kind.TRACKS);
        publish(LibraryChanged.Kind.PLAYLISTS);
    }

    /**
     * Checks every track's file and records which ones are missing. Blocking (one file-system check per track).
     *
     * @return the number of tracks whose file is missing
     */
    public int detectMissingFiles() {
        Map<Long, Boolean> changes = new HashMap<>();
        int missing = 0;
        for (Track t : snapshot.tracks) {
            boolean gone = !Files.isRegularFile(t.path());
            if (gone) missing++;
            if (gone != t.missing()) changes.put(t.id(), gone);
        }
        if (!changes.isEmpty()) {
            synchronized (writeLock) {
                store.setMissing(changes);
                reload();
            }
            publish(LibraryChanged.Kind.TRACKS);
        }
        return missing;
    }

    /** Records that a track's file turned out to be missing (or present again), e.g. when playback failed to open it. */
    public void markMissing(long trackId, boolean missing) {
        synchronized (writeLock) {
            Track t = snapshot.byId.get(trackId);
            if (t == null || t.missing() == missing) return;
            store.setMissing(Map.of(trackId, missing));
            refreshOne(trackId);
        }
        publish(LibraryChanged.Kind.TRACKS);
    }

    /** Re-reads one track after its play history changed and announces it. Called by the playback history. */
    public void playRecorded(long trackId) {
        synchronized (writeLock) {
            refreshOne(trackId);
        }
        publish(LibraryChanged.Kind.PLAYS);
    }

    // ------------------------------------------------------------------ lyrics
    /**
     * Finds the lyrics of a track: an .lrc file next to the audio file (synchronised), otherwise a .txt file
     * next to it, otherwise the lyrics tag embedded in the file. Blocking (file I/O).
     */
    public Lyrics lyrics(Track track) {
        Path file = track.path();
        Path folder = file.toAbsolutePath().getParent();
        String base = FileNameParser.baseName(file);
        if (folder != null) {
            for (String extension : new String[] {"lrc", "LRC"}) {
                Path lrc = folder.resolve(base + "." + extension);
                if (Files.isRegularFile(lrc)) {
                    Lyrics lyrics = LrcParser.parse(readText(lrc), lrc.getFileName().toString());
                    if (!lyrics.isEmpty()) return lyrics;
                }
            }
            for (String extension : new String[] {"txt", "TXT"}) {
                Path txt = folder.resolve(base + "." + extension);
                if (Files.isRegularFile(txt)) {
                    Lyrics lyrics = Lyrics.plain(readText(txt), txt.getFileName().toString());
                    if (!lyrics.isEmpty()) return lyrics;
                }
            }
        }
        try {
            String embedded = reader.read(file).lyrics();
            if (embedded.isBlank()) return Lyrics.NONE;
            return LrcParser.looksLikeLrc(embedded) ? LrcParser.parse(embedded, "embedded tag") : Lyrics.plain(embedded, "embedded tag");
        } catch (IOException e) {
            return Lyrics.NONE;
        }
    }

    private static String readText(Path file) {
        try {
            if (Files.size(file) > 2L * 1024 * 1024) return "";
            try {
                return Files.readString(file, StandardCharsets.UTF_8);
            } catch (MalformedInputException notUtf8) {
                return Files.readString(file, StandardCharsets.ISO_8859_1);
            }
        } catch (IOException e) {
            LOG.fine(() -> "Could not read " + file + ": " + e.getMessage());
            return "";
        }
    }

    // ------------------------------------------------------------------ snapshot
    private static String pathKey(Path path) { return TrackStore.key(path).toLowerCase(Locale.ROOT); }

    private void reload() {
        synchronized (writeLock) {
            List<Track> tracks = new ArrayList<>(store.loadAll());
            install(tracks);
        }
    }

    /** Replaces one track of the snapshot with its current database row (or drops it when the row is gone). */
    private Track refreshOne(long id) {
        Track fresh = store.load(id).orElse(null);
        List<Track> tracks = new ArrayList<>(snapshot.tracks.size());
        for (Track t : snapshot.tracks) if (t.id() != id) tracks.add(t);
        if (fresh != null) tracks.add(fresh);
        install(tracks);
        return fresh;
    }

    private void install(List<Track> tracks) {
        tracks.sort(LIBRARY_ORDER);
        Map<Long, Track> byId = new HashMap<>(tracks.size() * 2);
        Map<String, Track> byPath = new HashMap<>(tracks.size() * 2);
        for (Track t : tracks) {
            byId.put(t.id(), t);
            byPath.put(pathKey(t.path()), t);
        }
        snapshot = new Snapshot(List.copyOf(tracks), byId, byPath);
    }

    private void publish(LibraryChanged.Kind kind) { events.publish(new LibraryChanged(kind)); }

    /** For the playlist service, which shares the change event. */
    void publishPlaylistsChanged() { publish(LibraryChanged.Kind.PLAYLISTS); }
}
