package com.bybobylab.practice;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.guitar.RigLibrary;
import com.bybobylab.guitar.RigService;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import com.bybobylab.playback.PlaybackService;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.settings.SettingsService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * {@link PracticeHost} backed by the other modules: backing tracks come from the music library and are
 * played by the music player (so the queue, the history and the transport stay consistent), guitar tones
 * come from the preset library, and takes can be handed to a new recording project. Each collaborator is
 * optional - whatever is missing falls back to the engine-only behaviour of {@link EnginePracticeHost}.
 */
public final class IntegratedPracticeHost extends EnginePracticeHost {
    private final LibraryService library;
    private final PlaybackService playback;
    private final RigService rigs;
    private final RigLibrary rigLibrary;
    private final ProjectService projects;

    public IntegratedPracticeHost(AudioEngine engine, SettingsService settings, AppExecutors executors, LibraryService library, PlaybackService playback,
                                  RigService rigs, RigLibrary rigLibrary, ProjectService projects) {
        super(engine, settings, executors);
        this.library = library;
        this.playback = playback;
        this.rigs = rigs;
        this.rigLibrary = rigLibrary;
        this.projects = projects;
    }

    private boolean hasPlayer() { return library != null && playback != null; }

    private static BackingTrack backing(Track t) { return new BackingTrack(t.path(), t.title(), t.artist(), t.durationSeconds()); }

    // ------------------------------------------------------------------ backing track
    @Override public boolean hasLibrary() { return hasPlayer(); }

    @Override
    public List<BackingTrack> search(String query, int limit) {
        if (!hasPlayer()) return List.of();
        return library.search(query == null ? "" : query).stream().filter(t -> !t.missing()).limit(limit).map(IntegratedPracticeHost::backing).toList();
    }

    /**
     * Loads the track through the music player. A file that is not in the library yet is imported first,
     * because the player works on library tracks.
     */
    @Override
    public CompletableFuture<String> cue(BackingTrack track) {
        if (!hasPlayer()) return super.cue(track);
        return executors.onIo(() -> {
            Optional<Track> known = library.trackByPath(track.path());
            if (known.isEmpty()) {
                if (!Files.isRegularFile(track.path())) return "File not found: " + track.path();
                library.importPaths(List.of(track.path())).get();
                known = library.trackByPath(track.path());
                if (known.isEmpty()) return "The file is not a supported audio file";
            }
            playback.cue(List.of(known.get()), 0);
            return "";
        });
    }

    @Override
    public Optional<BackingTrack> current() { return hasPlayer() ? playback.current().map(IntegratedPracticeHost::backing) : super.current(); }

    @Override
    public void play() {
        if (hasPlayer()) playback.play();
        else super.play();
    }

    @Override
    public void pause() {
        if (hasPlayer()) playback.pause();
        else super.pause();
    }

    @Override
    public void seek(double seconds) {
        if (hasPlayer()) playback.seek(seconds);
        else super.seek(seconds);
    }

    @Override public double backingVolume() { return hasPlayer() ? playback.volume() : super.backingVolume(); }

    @Override
    public void setBackingVolume(double position) {
        if (hasPlayer()) playback.setVolume(position);
        else super.setBackingVolume(position);
    }

    // ------------------------------------------------------------------ guitar
    @Override
    public List<RigChoice> rigPresets() {
        if (rigLibrary == null || rigs == null) return List.of();
        return rigLibrary.presets().stream().map(p -> new RigChoice(p.id(), p.name(), p.category())).toList();
    }

    @Override public String currentRigName() { return rigs == null ? "" : rigs.currentName(); }

    @Override public boolean loadRigPreset(String id) { return rigs != null && rigs.loadPreset(id); }

    // ------------------------------------------------------------------ recording project
    @Override public boolean canSendToProject() { return projects != null; }

    @Override
    public CompletableFuture<String> sendToNewProject(String projectName, PracticeTake take) {
        if (projects == null) return super.sendToNewProject(projectName, take);
        return executors.onIo(() -> {
            Path guitar = take.audiblePath();
            if (guitar == null || !Files.isRegularFile(guitar)) throw new IllegalStateException("The audio file of this take no longer exists");
            Project project = projects.createProject(projectName);
            if (PracticeService.canReviewWithBacking(take)) {
                // the backing track from the position it was at when the take began
                Clip clip = projects.addAudioTrack(project, take.backingPath(), "Backing track").clips.get(0);
                clip.offset = Math.min(Math.max(0.0, take.backingPosition()), Math.max(0.0, clip.fileDuration - 0.1));
                clip.length = Math.max(0.1, Math.min(take.seconds(), clip.fileDuration - clip.offset));
            }
            // the take, shifted by its round-trip latency so that it lines up with the backing track
            Clip clip = projects.addAudioTrack(project, guitar, "Guitar take").clips.get(0);
            clip.offset = Math.min(Math.max(0.0, take.latencySeconds()), Math.max(0.0, clip.fileDuration - 0.1));
            clip.length = Math.max(0.1, clip.fileDuration - clip.offset);
            if (take.diPath() != null && Files.isRegularFile(take.diPath())) {
                clip.diFile = project.relativize(projects.importAudio(project, take.diPath(), true, null));  // keeps re-amping possible
            }
            project.markDirty();
            projects.save(project);
            projects.makeCurrent(project);
            return project.name;
        });
    }
}
