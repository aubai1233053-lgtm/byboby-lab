package com.bybobylab.practice;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.MusicOpenResult;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * {@link PracticeHost} that uses nothing but the audio engine: backing tracks are opened from files, there
 * is no library to search, no preset list and no project hand-over. It is the base of the integrated host
 * and what practice mode runs on when started without the other modules.
 */
public class EnginePracticeHost implements PracticeHost {
    protected final AudioEngine engine;
    protected final SettingsService settings;
    protected final AppExecutors executors;
    private volatile BackingTrack current;

    public EnginePracticeHost(AudioEngine engine, SettingsService settings, AppExecutors executors) {
        this.engine = engine;
        this.settings = settings;
        this.executors = executors;
    }

    @Override public boolean hasLibrary() { return false; }

    @Override public List<BackingTrack> search(String query, int limit) { return List.of(); }

    @Override
    public CompletableFuture<String> cue(BackingTrack track) {
        return executors.onAudioControl(() -> {
            MusicOpenResult r = engine.musicOpen(track.path(), false, 0.0);
            if (!r.ok()) return r.error().isEmpty() ? "The file could not be opened" : r.error();
            current = new BackingTrack(track.path(), track.title(), track.artist(), r.seconds() > 0 ? r.seconds() : track.durationSeconds());
            engine.musicSetVolume(gain(backingVolume()));
            return "";
        });
    }

    @Override public Optional<BackingTrack> current() { return Optional.ofNullable(current); }

    @Override public void play() { engine.musicPlay(); }

    @Override public void pause() { engine.musicPause(); }

    @Override public void seek(double seconds) { engine.musicSeek(seconds); }

    @Override public double backingVolume() { return settings.getDouble(SettingKeys.PLAYBACK_VOLUME, 0.8); }

    @Override
    public void setBackingVolume(double position) {
        double p = Math.max(0, Math.min(1, position));
        settings.put(SettingKeys.PLAYBACK_VOLUME, p);
        engine.musicSetVolume(gain(p));
    }

    /** The volume fader law of the music player: a square taper from silence to unity. */
    protected static float gain(double position) { return (float) (position * position); }

    @Override public List<RigChoice> rigPresets() { return List.of(); }

    @Override public String currentRigName() { return ""; }

    @Override public boolean loadRigPreset(String id) { return false; }

    @Override public boolean canSendToProject() { return false; }

    @Override
    public CompletableFuture<String> sendToNewProject(String projectName, PracticeTake take) {
        return CompletableFuture.failedFuture(new IllegalStateException("The recording module is not available"));
    }
}
