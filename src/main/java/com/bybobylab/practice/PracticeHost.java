package com.bybobylab.practice;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * What practice mode needs from the rest of the application: a backing-track player, the music library to
 * pick from, the guitar presets, and a way to hand a take over to a recording project. The practice code
 * depends only on this interface; {@link EnginePracticeHost} implements it with the audio engine alone and
 * {@code IntegratedPracticeHost} with the music, guitar and recording modules.
 */
public interface PracticeHost {

    /** A backing track: any audio file, with what is known about it. */
    record BackingTrack(Path path, String title, String artist, double durationSeconds) {
        /** "Artist - Title", or just the title. */
        public String display() { return artist == null || artist.isBlank() ? title : artist + " - " + title; }
    }

    /** A guitar preset that can be loaded while practising. */
    record RigChoice(String id, String name, String category) {
        @Override public String toString() { return name; }
    }

    // ---- backing track ----
    /** Whether a music library is available to search (otherwise only "Open file" is offered). */
    boolean hasLibrary();

    /** Library tracks matching the text (all tracks for an empty query), best matches first, at most {@code limit}. */
    List<BackingTrack> search(String query, int limit);

    /** Loads a track paused at its beginning. Completes with "" or an error message. */
    CompletableFuture<String> cue(BackingTrack track);

    /** The backing track that is loaded, if any. */
    Optional<BackingTrack> current();

    void play();

    void pause();

    void seek(double seconds);

    /** Backing-track level as a fader position 0..1. */
    double backingVolume();

    void setBackingVolume(double position);

    // ---- guitar ----
    List<RigChoice> rigPresets();

    /** Name of the rig that is live right now ("" when unknown). */
    String currentRigName();

    /** Loads a preset into the live guitar rig. */
    boolean loadRigPreset(String id);

    // ---- recording project ----
    boolean canSendToProject();

    /**
     * Creates a recording project containing the take (and its backing track, when given) on separate
     * tracks, aligned as they were played. Completes with the project's name, or fails with a message.
     */
    CompletableFuture<String> sendToNewProject(String projectName, PracticeTake take);
}
