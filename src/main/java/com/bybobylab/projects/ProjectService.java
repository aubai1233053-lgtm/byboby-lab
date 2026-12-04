package com.bybobylab.projects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.app.AppPaths;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Creates, opens, saves and organises recording projects, and knows which one is open.
 *
 * <p>A project is a folder (see {@link Project}); this service is the only code that creates, renames,
 * copies or deletes such folders, and it keeps the SQLite index of known projects ({@link ProjectIndex}) in
 * step. All methods do file I/O and are meant for a worker thread - except that the model of the open
 * project must only be serialised on the thread that edits it, which is why saving is split into
 * {@link #snapshot} (model thread, fast) and {@link #write(Snapshot)} (worker thread). {@link #save} does both
 * at once for callers that own the project they are saving.
 *
 * <p>Failures are reported as {@link ProjectException} with a message for the user.
 *
 * <p>Events (published on the application's event bus, on the calling thread): {@link CurrentChanged},
 * {@link ListChanged}, {@link Saved}, {@link ContentChanged}.
 */
public final class ProjectService {
    private static final Logger LOG = Logger.getLogger(ProjectService.class.getName());

    /** The open project changed; {@code project} is null when the project was closed. */
    public record CurrentChanged(Project project) {}

    /** The set of known projects or their metadata changed. */
    public record ListChanged() {}

    /** A project was written to its project.json. */
    public record Saved(Project project) {}

    /** A project was changed directly through this service (for example a track was added by another module). */
    public record ContentChanged(Project project) {}

    /** Orders of the project browser. */
    public enum Sort { RECENT, NAME, MODIFIED }

    /**
     * The state of a project at one moment, ready to be written by a worker thread.
     *
     * @param changeCount {@link Project#changeCount()} when the snapshot was taken
     */
    public record Snapshot(Project project, Path folder, String json, String name, long modified, double lengthSeconds, int trackCount, long changeCount) {}

    private final SettingsService settings;
    private final EventBus events;
    private final AudioEngine engine;
    private final ProjectIndex index;
    private volatile Project current;
    private volatile int backupsToKeep = ProjectStore.DEFAULT_BACKUPS;

    public ProjectService(Database database, SettingsService settings, EventBus events, AudioEngine engine) {
        this.settings = settings;
        this.events = events;
        this.engine = engine;
        this.index = new ProjectIndex(database);
    }

    /** How many previous versions of project.json are kept in backups\ (default 20). */
    public void setBackupsToKeep(int count) { backupsToKeep = Math.max(1, count); }

    /** The folder new projects are created in (setting {@code general.projectsFolder}). */
    public Path projectsFolder() {
        String configured = settings.getString(SettingKeys.PROJECTS_FOLDER, "");
        return configured.isBlank() ? AppPaths.defaultProjectsDir() : Path.of(configured);
    }

    // ------------------------------------------------------------------ create / open / close
    /** Creates and stores an empty project in the configured projects folder. The folder name is made unique. It is not opened. */
    public Project createProject(String name) { return createProject(name, projectsFolder()); }

    /** Creates and stores an empty project as a new folder inside {@code parentFolder}. */
    public Project createProject(String name, Path parentFolder) {
        String wanted = name == null || name.isBlank() ? "Untitled" : name.trim();
        try {
            Files.createDirectories(parentFolder);
            Path folder = uniqueFolder(parentFolder, AudioFiles.safeName(wanted));
            Project project = new Project();
            // a second "Demo" becomes "Demo 2" in the list as well as on disk
            String folderName = folder.getFileName().toString(), safe = AudioFiles.safeName(wanted);
            project.name = folderName.equals(safe) ? wanted : wanted + folderName.substring(safe.length());
            project.tempo = Math.max(30.0, Math.min(300.0, settings.getDouble(SettingKeys.RECORDING_TEMPO, 120.0)));
            project.beatsPerBar = Math.max(1, Math.min(12, settings.getInt(SettingKeys.RECORDING_BEATS_PER_BAR, 4)));
            project.setFolder(folder);
            ProjectStore.createLayout(folder);
            save(project);
            return project;
        } catch (IOException e) {
            throw new ProjectException("The project could not be created in " + parentFolder + ": " + reason(e), e);
        }
    }

    /** Reads a project without opening it. */
    public Project load(Path projectFolder) {
        try {
            return ProjectStore.load(projectFolder);
        } catch (IOException e) {
            throw new ProjectException("The project in " + projectFolder + " could not be read: " + reason(e), e);
        }
    }

    /**
     * Opens the saved state of a project and makes it the current one. An autosave, if any, is left alone -
     * check {@link #hasRecoverableAutosave} first and call {@link #openRecovered} or {@link #discardAutosave}
     * according to the user's choice.
     */
    public Project open(Path projectFolder) {
        Project project = load(projectFolder);
        makeCurrent(project);
        return project;
    }

    /** True when unsaved work from an earlier session can be recovered for this project. */
    public boolean hasRecoverableAutosave(Path projectFolder) { return ProjectStore.hasNewerAutosave(projectFolder); }

    /** Opens the autosaved state instead of the saved one. The project is dirty until the user saves it. */
    public Project openRecovered(Path projectFolder) {
        try {
            Project project = ProjectStore.loadAutosave(projectFolder);
            project.markDirty();
            project.markAutosaved(project.changeCount());
            makeCurrent(project);
            return project;
        } catch (IOException e) {
            throw new ProjectException("The autosaved state of " + projectFolder.getFileName() + " could not be read: " + reason(e), e);
        }
    }

    /** Throws away the autosave of a project (the user chose the saved version). */
    public void discardAutosave(Path projectFolder) {
        try {
            ProjectStore.discardAutosave(projectFolder);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not remove the autosave in " + projectFolder, e);
        }
    }

    /** Makes an already loaded (or newly created) project the current one and records it as recently opened. */
    public void makeCurrent(Project project) {
        current = project;
        if (project != null && project.folder() != null) {
            index.upsert(project.folder(), project.name, project.modified, project.length(), project.tracks.size());
            index.touchOpened(project.folder(), System.currentTimeMillis());
        }
        events.publish(new CurrentChanged(project));
        events.publish(new ListChanged());
    }

    public void closeCurrent() {
        if (current == null) return;
        current = null;
        events.publish(new CurrentChanged(null));
    }

    /** The open project, if any. */
    public Optional<Project> current() { return Optional.ofNullable(current); }

    public boolean isCurrent(Path projectFolder) {
        Project p = current;
        return p != null && p.folder() != null && projectFolder != null && p.folder().equals(projectFolder.toAbsolutePath().normalize());
    }

    // ------------------------------------------------------------------ save
    /** Saves a project now: backs up the previous project.json, replaces it atomically and removes the autosave. */
    public void save(Project project) {
        Snapshot s = snapshot(project);
        write(s);
        project.markSaved(s.changeCount());
    }

    /**
     * Captures the project as it is right now (and stamps it as modified). Call on the thread that edits the
     * project; hand the result to {@link #write(Snapshot)} or {@link #writeAutosave(Snapshot)} on a worker and
     * afterwards call {@link Project#markSaved} / {@link Project#markAutosaved} with {@link Snapshot#changeCount()}.
     */
    public Snapshot snapshot(Project project) {
        if (project.folder() == null) throw new ProjectException("The project has no folder yet.");
        project.modified = System.currentTimeMillis();
        return new Snapshot(project, project.folder(), ProjectFormat.write(project), project.name, project.modified, project.length(), project.tracks.size(),
                project.changeCount());
    }

    /** Writes a snapshot as the project file (with backup) and refreshes the index. */
    public void write(Snapshot s) {
        try {
            ProjectStore.save(s.folder(), s.json(), backupsToKeep);
        } catch (IOException e) {
            throw new ProjectException("The project could not be saved to " + s.folder() + ": " + reason(e), e);
        }
        index.upsert(s.folder(), s.name(), s.modified(), s.lengthSeconds(), s.trackCount());
        events.publish(new Saved(s.project()));
        events.publish(new ListChanged());
    }

    /** Writes a snapshot as the autosave file; the saved project is not touched. */
    public void writeAutosave(Snapshot s) {
        try {
            ProjectStore.writeAutosave(s.folder(), s.json());
        } catch (IOException e) {
            throw new ProjectException("Autosave failed for " + s.folder() + ": " + reason(e), e);
        }
    }

    /** Autosaves a project now if it has changes that are not on disk yet. Returns whether something was written. */
    public boolean autosave(Project project) {
        if (project.folder() == null || !project.needsAutosave()) return false;
        Snapshot s = snapshot(project);
        writeAutosave(s);
        project.markAutosaved(s.changeCount());
        return true;
    }

    // ------------------------------------------------------------------ organise
    /**
     * "Save as": stores the project (in its present state) under a new name in a new folder next to the old
     * one, copying its audio and presets. The project object continues as the new project; the original
     * folder keeps its last saved state.
     */
    public void saveAs(Project project, String newName) {
        String wanted = newName == null || newName.isBlank() ? project.name + " copy" : newName.trim();
        Path target = copyFilesForSaveAs(project, wanted);
        continueIn(project, target, wanted);
        save(project);
    }

    /**
     * First half of "save as", the slow part, for a worker thread: creates the new folder next to the
     * project's and copies audio and presets into it. The project itself is not touched. Returns the new folder.
     */
    public Path copyFilesForSaveAs(Project project, String newName) {
        Path old = project.folder();
        if (old == null) throw new ProjectException("The project has no folder yet.");
        try {
            Path target = uniqueFolder(old.getParent(), AudioFiles.safeName(newName));
            ProjectStore.createLayout(target);
            ProjectStore.copyTree(old.resolve(ProjectStore.AUDIO_DIR), target.resolve(ProjectStore.AUDIO_DIR));
            ProjectStore.copyTree(old.resolve(ProjectStore.PRESETS_DIR), target.resolve(ProjectStore.PRESETS_DIR));
            return target;
        } catch (IOException e) {
            throw new ProjectException("The copy could not be created: " + reason(e), e);
        }
    }

    /**
     * Second half of "save as", on the thread that edits the project: the project becomes a new project
     * (new id and name) living in {@code folder}. It is dirty until saved.
     */
    public void continueIn(Project project, Path folder, String newName) {
        boolean wasCurrent = current == project;
        project.id = java.util.UUID.randomUUID().toString();
        project.name = newName;
        project.created = System.currentTimeMillis();
        project.setFolder(folder);
        project.markDirty();
        if (wasCurrent) {
            index.upsert(project.folder(), project.name, project.modified, project.length(), project.tracks.size());
            index.touchOpened(folder, System.currentTimeMillis());
            events.publish(new CurrentChanged(project));
        }
        events.publish(new ListChanged());
    }

    /** Copies a stored project (project file, audio, presets - not its backups or exports) to a new folder next to it. Returns the new folder. */
    public Path duplicate(Path projectFolder, String newName) {
        Project source = load(projectFolder);
        String wanted = newName == null || newName.isBlank() ? source.name + " copy" : newName.trim();
        try {
            Path target = uniqueFolder(projectFolder.toAbsolutePath().normalize().getParent(), AudioFiles.safeName(wanted));
            ProjectStore.createLayout(target);
            ProjectStore.copyTree(projectFolder.resolve(ProjectStore.AUDIO_DIR), target.resolve(ProjectStore.AUDIO_DIR));
            ProjectStore.copyTree(projectFolder.resolve(ProjectStore.PRESETS_DIR), target.resolve(ProjectStore.PRESETS_DIR));
            source.id = java.util.UUID.randomUUID().toString();
            source.name = wanted;
            source.created = System.currentTimeMillis();
            source.setFolder(target);
            save(source);
            return target;
        } catch (IOException e) {
            throw new ProjectException("The project could not be duplicated: " + reason(e), e);
        }
    }

    /**
     * Renames a project: its folder is renamed (when the new name gives a different folder name) and the name
     * inside project.json is changed. Unsaved edits of an open project are not written by this. If the folder
     * cannot be renamed nothing is changed. Returns the folder the project is in afterwards.
     */
    public Path rename(Path projectFolder, String newName) {
        if (newName == null || newName.isBlank()) throw new ProjectException("A project needs a name.");
        String wanted = newName.trim();
        Path folder = projectFolder.toAbsolutePath().normalize();
        if (!ProjectStore.isProjectFolder(folder)) throw new ProjectException(folder + " is not a project folder.");
        String safe = AudioFiles.safeName(wanted);
        Path target = folder;
        try {
            if (!folder.getFileName().toString().equalsIgnoreCase(safe)) {
                target = uniqueFolder(folder.getParent(), safe);
                try {
                    Files.move(folder, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    throw new ProjectException("The project folder could not be renamed - a file in it may be open in another program. Nothing was changed. ("
                            + reason(e) + ")", e);
                }
            } else if (!folder.getFileName().toString().equals(safe)) {
                // only the capitalisation changes: Windows needs an intermediate name
                Path temp = uniqueFolder(folder.getParent(), safe + " renaming");
                Files.move(folder, temp, StandardCopyOption.ATOMIC_MOVE);
                target = folder.resolveSibling(safe);
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            }
            for (String file : new String[] {ProjectStore.PROJECT_FILE, ProjectStore.AUTOSAVE_FILE}) patchName(target.resolve(file), wanted);
        } catch (IOException e) {
            throw new ProjectException("The project could not be renamed: " + reason(e), e);
        }
        index.move(folder, target, wanted);
        Project open = current;
        if (open != null && folder.equals(open.folder())) {
            open.name = wanted;
            open.setFolder(target);
            events.publish(new CurrentChanged(open));
        }
        events.publish(new ListChanged());
        return target;
    }

    private static void patchName(Path file, String name) throws IOException {
        if (!Files.isRegularFile(file)) return;
        JsonNode node = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
        if (!node.isObject()) return;
        ((ObjectNode) node).put("name", name);
        java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(file);
        ProjectStore.writeAtomically(file, Json.pretty(node));
        Files.setLastModifiedTime(file, time);  // renaming must not make an old autosave look newer than the project
    }

    /** Deletes a project folder with everything in it and forgets it. Only folders that contain a project.json are deleted. */
    public void delete(Path projectFolder) {
        Path folder = projectFolder.toAbsolutePath().normalize();
        if (Files.exists(folder)) {
            if (!ProjectStore.isProjectFolder(folder)) throw new ProjectException(folder + " does not contain a Byboby-lab project and was not deleted.");
            if (isCurrent(folder)) closeCurrent();
            try {
                ProjectStore.deleteTree(folder);
            } catch (IOException e) {
                throw new ProjectException("The project folder could not be deleted completely: " + reason(e), e);
            }
        } else if (isCurrent(folder)) {
            closeCurrent();
        }
        index.remove(folder);
        events.publish(new ListChanged());
    }

    /** Adds an existing project folder (for example one copied from another computer) to the list. */
    public ProjectInfo addExisting(Path projectFolder) {
        Path folder = projectFolder.toAbsolutePath().normalize();
        if (!ProjectStore.isProjectFolder(folder)) throw new ProjectException(folder + " is not a Byboby-lab project folder (it has no project.json).");
        Project p = load(folder);
        index.upsert(folder, p.name, p.modified, p.length(), p.tracks.size());
        events.publish(new ListChanged());
        return new ProjectInfo(folder, p.name, 0, p.modified, p.length(), p.tracks.size(), true);
    }

    /** Forgets a project without touching its folder. */
    public void removeFromList(Path projectFolder) {
        index.remove(projectFolder);
        events.publish(new ListChanged());
    }

    /**
     * The known projects: everything in the index plus project folders found in the configured projects
     * folder. Entries whose folder has disappeared are returned with {@code available == false}.
     *
     * @param search case-insensitive text the name must contain; null or blank for all
     */
    public List<ProjectInfo> list(Sort sort, String search) {
        discover();
        String needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<ProjectInfo> list = new ArrayList<>();
        for (ProjectIndex.Row r : index.all()) {
            if (!needle.isEmpty() && !r.name().toLowerCase(Locale.ROOT).contains(needle)) continue;
            list.add(new ProjectInfo(r.folder(), r.name(), r.lastOpened(), r.modified(), r.lengthSeconds(), r.trackCount(), ProjectStore.isProjectFolder(r.folder())));
        }
        Comparator<ProjectInfo> order = switch (sort == null ? Sort.RECENT : sort) {
            case NAME -> Comparator.comparing((ProjectInfo p) -> p.name().toLowerCase(Locale.ROOT));
            case MODIFIED -> Comparator.comparingLong(ProjectInfo::modified).reversed();
            case RECENT -> Comparator.comparingLong(ProjectInfo::lastOpened).reversed().thenComparing(Comparator.comparingLong(ProjectInfo::modified).reversed());
        };
        list.sort(order.thenComparing(p -> p.folder().toString()));
        return list;
    }

    /** The most recently opened projects that still exist. */
    public List<ProjectInfo> recent(int limit) {
        return list(Sort.RECENT, null).stream().filter(p -> p.available() && p.lastOpened() > 0).limit(Math.max(0, limit)).toList();
    }

    /** Folder of the project that was opened last and still exists. */
    public Optional<Path> lastOpened() { return recent(1).stream().map(ProjectInfo::folder).findFirst(); }

    /** Drops every entry whose folder no longer exists. Returns how many were removed. */
    public int pruneMissing() {
        int removed = 0;
        for (ProjectIndex.Row r : index.all()) {
            if (!ProjectStore.isProjectFolder(r.folder())) {
                index.remove(r.folder());
                removed++;
            }
        }
        if (removed > 0) events.publish(new ListChanged());
        return removed;
    }

    /** Indexes project folders that appeared in the projects folder without going through this service. */
    private void discover() {
        Path root = projectsFolder();
        if (!Files.isDirectory(root)) return;
        Set<String> known = new HashSet<>();
        for (ProjectIndex.Row r : index.all()) known.add(ProjectIndex.key(r.folder()).toLowerCase(Locale.ROOT));
        try (Stream<Path> children = Files.list(root)) {
            for (Path child : children.filter(ProjectStore::isProjectFolder).toList()) {
                if (known.contains(ProjectIndex.key(child).toLowerCase(Locale.ROOT))) continue;
                try {
                    Project p = ProjectStore.load(child);
                    index.upsert(child, p.name, p.modified, p.length(), p.tracks.size());
                } catch (IOException | RuntimeException e) {
                    LOG.fine(() -> "Skipping unreadable project folder " + child + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "The projects folder could not be listed", e);
        }
    }

    // ------------------------------------------------------------------ audio
    /**
     * Brings an audio file into a project. With {@code copy} (the default in the application) the file is
     * copied into the project's audio folder under a unique name and that copy is returned; without it the
     * original location is returned and the project will refer to it by absolute path. Files that already lie
     * inside the project folder are never copied.
     *
     * @param progress receives 0..1 while copying; may be null
     */
    public Path importAudio(Project project, Path source, boolean copy, DoubleConsumer progress) {
        Path abs = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(abs)) throw new ProjectException("The file " + abs + " does not exist.");
        if (project.folder() == null) throw new ProjectException("The project has no folder yet.");
        if (!copy || abs.startsWith(project.folder())) {
            if (progress != null) progress.accept(1.0);
            return abs;
        }
        Path target = AudioFiles.unique(project.audioDir(), AudioFiles.safeName(AudioFiles.baseName(abs)), AudioFiles.extension(abs));
        try {
            AudioFiles.copy(abs, target, progress);
        } catch (IOException e) {
            throw new ProjectException("The file " + abs.getFileName() + " could not be copied into the project: " + reason(e), e);
        }
        return target;
    }

    /**
     * Adds an audio file to a project as a new track holding one clip at the start of the timeline. The file
     * is copied into the project's audio folder. The project is changed in memory (and marked dirty) - call
     * {@link #save} to store it.
     */
    public Track addAudioTrack(Project project, Path audioFile, String trackName) { return addAudioTrack(project, audioFile, trackName, 0.0); }

    /** As {@link #addAudioTrack(Project, Path, String)}, with the clip starting at {@code startSeconds}. */
    public Track addAudioTrack(Project project, Path audioFile, String trackName, double startSeconds) {
        if (project.tracks.size() >= engine.description().maxTracks()) {
            throw new ProjectException("A project can have at most " + engine.description().maxTracks() + " tracks.");
        }
        Path stored = importAudio(project, audioFile, true, null);
        double seconds = AudioFiles.duration(engine, stored);
        if (seconds <= 0.0) {
            if (!stored.equals(audioFile.toAbsolutePath().normalize())) {
                try {
                    Files.deleteIfExists(stored);
                } catch (IOException ignored) {
                    // an unreadable copy left behind does no harm
                }
            }
            throw new ProjectException(audioFile.getFileName() + " cannot be read as audio.");
        }
        Track track = new Track();
        track.name = trackName == null || trackName.isBlank() ? AudioFiles.baseName(audioFile) : trackName.trim();
        track.color = Track.PALETTE.get(project.tracks.size() % Track.PALETTE.size());
        Clip clip = new Clip();
        clip.name = AudioFiles.baseName(audioFile);
        clip.file = project.relativize(stored);
        clip.start = Math.max(0.0, startSeconds);
        clip.length = seconds;
        clip.fileDuration = seconds;
        clip.source = Clip.SOURCE_IMPORT;
        track.clips.add(clip);
        project.tracks.add(track);
        project.markDirty();
        events.publish(new ContentChanged(project));
        return track;
    }

    // ------------------------------------------------------------------ helpers
    /** {@code parent/name}, or {@code parent/name 2}, ... - the first folder that does not exist. */
    static Path uniqueFolder(Path parent, String name) {
        Path candidate = parent.resolve(name);
        for (int n = 2; Files.exists(candidate); n++) candidate = parent.resolve(name + " " + n);
        return candidate;
    }

    private static String reason(Exception e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }
}
