package com.bybobylab.projects;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Reads and writes the files of one project folder. Stateless; every method works on the folder it is given.
 *
 * <ul>
 *   <li><b>Atomic writes.</b> {@code project.json} and the autosave are written to a temporary file that then
 *       replaces the target, so a crash or power cut never leaves a half-written project.</li>
 *   <li><b>Backups.</b> Before {@code project.json} is replaced, the previous version is copied to
 *       {@code backups\project-<timestamp>.json}; only the newest N are kept.</li>
 *   <li><b>Autosave.</b> Unsaved work goes to {@code project.autosave.json}. A successful save removes it; if it
 *       is newer than {@code project.json} when a project is opened, the application offers to recover it.</li>
 * </ul>
 */
public final class ProjectStore {
    private ProjectStore() {}

    public static final String PROJECT_FILE = "project.json";
    public static final String AUTOSAVE_FILE = "project.autosave.json";
    public static final String AUDIO_DIR = "audio";
    public static final String EXPORTS_DIR = "exports";
    public static final String PRESETS_DIR = "presets";
    public static final String BACKUPS_DIR = "backups";
    public static final int DEFAULT_BACKUPS = 20;

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /** True when the folder holds a project (has a project.json). */
    public static boolean isProjectFolder(Path folder) { return folder != null && Files.isRegularFile(folder.resolve(PROJECT_FILE)); }

    /** Creates the folder and its sub-folders. */
    public static void createLayout(Path folder) throws IOException {
        for (String dir : new String[] {AUDIO_DIR, EXPORTS_DIR, PRESETS_DIR, BACKUPS_DIR}) Files.createDirectories(folder.resolve(dir));
    }

    /**
     * Stores {@code json} as the project file: backs up the previous version, replaces the file atomically,
     * prunes old backups and removes the autosave (it is now out of date).
     */
    public static void save(Path folder, String json, int keepBackups) throws IOException {
        createLayout(folder);
        Path target = folder.resolve(PROJECT_FILE);
        if (Files.isRegularFile(target)) {
            Path backups = folder.resolve(BACKUPS_DIR);
            String stamp = LocalDateTime.now().format(STAMP);
            Path backup = backups.resolve("project-" + stamp + "-000.json");
            for (int n = 1; Files.exists(backup); n++) backup = backups.resolve(String.format("project-%s-%03d.json", stamp, n));
            Files.copy(target, backup, StandardCopyOption.COPY_ATTRIBUTES);
            pruneBackups(folder, keepBackups);
        }
        writeAtomically(target, json);
        discardAutosave(folder);
    }

    /** Backups of the project file, newest first. */
    public static List<Path> backups(Path folder) throws IOException {
        Path dir = folder.resolve(BACKUPS_DIR);
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> list = new ArrayList<>(files.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("project-") && n.endsWith(".json");
            }).toList());
            list.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());  // the name is the timestamp
            return list;
        }
    }

    private static void pruneBackups(Path folder, int keep) throws IOException {
        List<Path> all = backups(folder);
        for (int i = Math.max(0, keep); i < all.size(); i++) Files.deleteIfExists(all.get(i));
    }

    public static void writeAutosave(Path folder, String json) throws IOException {
        Files.createDirectories(folder);
        writeAtomically(folder.resolve(AUTOSAVE_FILE), json);
    }

    /** True when an autosave exists that is newer than the saved project (or the project file is gone). */
    public static boolean hasNewerAutosave(Path folder) {
        Path auto = folder.resolve(AUTOSAVE_FILE), saved = folder.resolve(PROJECT_FILE);
        try {
            if (!Files.isRegularFile(auto) || Files.size(auto) == 0) return false;
            if (!Files.isRegularFile(saved)) return true;
            return Files.getLastModifiedTime(auto).compareTo(Files.getLastModifiedTime(saved)) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    public static void discardAutosave(Path folder) throws IOException { Files.deleteIfExists(folder.resolve(AUTOSAVE_FILE)); }

    /** Loads the saved project. */
    public static Project load(Path folder) throws IOException { return read(folder, folder.resolve(PROJECT_FILE)); }

    /** Loads the autosaved state instead of the saved one. */
    public static Project loadAutosave(Path folder) throws IOException { return read(folder, folder.resolve(AUTOSAVE_FILE)); }

    private static Project read(Path folder, Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("There is no " + file.getFileName() + " in " + folder);
        Project project = ProjectFormat.parse(Files.readString(file, StandardCharsets.UTF_8));
        project.setFolder(folder);
        return project;
    }

    /** Writes text to a temporary sibling and moves it over the target in one step. */
    public static void writeAtomically(Path target, String text) throws IOException {
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Copies a directory tree (used by duplicate / save as). */
    public static void copyTree(Path source, Path target) throws IOException {
        if (!Files.isDirectory(source)) return;
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file).toString()), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Deletes a directory tree. */
    public static void deleteTree(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) throw exc;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
