package com.bybobylab.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where Byboby-lab keeps its files.
 * <pre>
 *   %APPDATA%\Byboby-lab\            application data (override with -Dbybobylab.home=... or BYBOBYLAB_HOME)
 *     bybobylab.db                  SQLite database (library, playlists, settings, presets, project index)
 *     logs\                      rolling log files
 *     cache\artwork\             extracted album artwork
 *     cache\peaks\               waveform overview cache
 *     impulse-responses\         user cabinet IRs copied on import
 *   Documents\Byboby-lab Projects\   default project folder (configurable)
 *   Documents\Byboby-lab Practice\   practice takes
 * </pre>
 */
public final class AppPaths {
    private final Path home;

    public AppPaths(Path home) {
        this.home = home.toAbsolutePath();
        for (Path dir : new Path[] {this.home, logs(), artworkCache(), peaksCache(), impulseResponses()}) {
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot create " + dir, e);
            }
        }
    }

    /** Resolves the data directory from -Dbybobylab.home, BYBOBYLAB_HOME or %APPDATA%. */
    public static AppPaths detect() {
        String override = System.getProperty("bybobylab.home");
        if (override == null || override.isBlank()) override = System.getenv("BYBOBYLAB_HOME");
        if (override != null && !override.isBlank()) return new AppPaths(Path.of(override));
        String appData = System.getenv("APPDATA");
        Path base = appData != null && !appData.isBlank() ? Path.of(appData) : Path.of(System.getProperty("user.home"), ".config");
        Path home = base.resolve("Byboby-lab");
        migrateLegacyHome(base.resolve(LEGACY_HOME), home);
        return new AppPaths(home);
    }

    /** The program was called SONORA until 2026-12-04; its data folder and database had that name. */
    static final String LEGACY_HOME = "SONORA", LEGACY_DATABASE = "sonora.db";

    /**
     * First start after the rename: copies the old data folder (library, settings, presets, logs, caches,
     * imported impulse responses) to the new one and renames the database. The old folder is left as it was.
     * Does nothing when the new folder already exists or there is no old one. A failed copy is removed again
     * so that the next start can retry; the program then starts with an empty folder.
     */
    static void migrateLegacyHome(Path legacy, Path home) {
        if (Files.exists(home) || !Files.isDirectory(legacy)) return;
        Path partial = home.resolveSibling(home.getFileName() + ".migrating");
        try {
            deleteTree(partial);
            try (var walk = Files.walk(legacy)) {
                for (Path source : (Iterable<Path>) walk::iterator) {
                    Path relative = legacy.relativize(source);
                    String name = relative.toString();
                    if (name.startsWith(LEGACY_DATABASE)) name = "bybobylab.db" + name.substring(LEGACY_DATABASE.length());  // -wal, -shm, -journal too
                    Path target = partial.resolve(name);
                    if (Files.isDirectory(source)) Files.createDirectories(target);
                    else Files.copy(source, target);
                }
            }
            Files.move(partial, home);
        } catch (IOException | RuntimeException e) {
            System.err.println("Byboby-lab: could not copy the old SONORA data folder " + legacy + ": " + e);
            try {
                deleteTree(partial);
            } catch (IOException ignored) {
                // left for the next start to clear
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }


    public Path home() { return home; }

    public Path database() { return home.resolve("bybobylab.db"); }

    public Path logs() { return home.resolve("logs"); }

    public Path artworkCache() { return home.resolve("cache").resolve("artwork"); }

    public Path peaksCache() { return home.resolve("cache").resolve("peaks"); }

    public Path impulseResponses() { return home.resolve("impulse-responses"); }

    public static Path documents() {
        Path docs = Path.of(System.getProperty("user.home"), "Documents");
        return Files.isDirectory(docs) ? docs : Path.of(System.getProperty("user.home"));
    }

    public static Path defaultProjectsDir() { return documents().resolve("Byboby-lab Projects"); }

    public static Path defaultPracticeDir() { return documents().resolve("Byboby-lab Practice"); }

    public static Path defaultMusicDir() {
        Path music = Path.of(System.getProperty("user.home"), "Music");
        return Files.isDirectory(music) ? music : Path.of(System.getProperty("user.home"));
    }
}
