package com.bybobylab.recording;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.AudioFiles;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.Timeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Re-amping: runs the dry DI recording of a take through a different rig, offline, and adds the result to
 * the take's group as a new take, so the original and the re-amped sound can be compared by switching takes.
 *
 * <p>Only clips that were recorded with "record DI" on have a DI file. The re-amped file has the same timing
 * as the DI (plus the tail of delays and reverbs), so the new take uses the clip's position, offset and
 * length unchanged.
 */
public final class ReampService {

    /** Result of {@link #render}. {@code cancelled} is set when the user stopped it. */
    public record Outcome(boolean ok, boolean cancelled, String error, Path file, double seconds, String warnings) {}

    private final AudioEngine engine;
    private final SettingsService settings;

    public ReampService(AudioEngine engine, SettingsService settings) {
        this.engine = engine;
        this.settings = settings;
    }

    /** A new, unused file in the project's audio folder for a re-amp of {@code clip} with the named tone. */
    public Path targetFor(Project project, Clip clip, String toneName) {
        String base = AudioFiles.safeName((clip.name.isBlank() ? "take" : clip.name) + " reamp" + (toneName == null || toneName.isBlank() ? "" : " " + toneName));
        return AudioFiles.unique(project.audioDir(), base, "wav");
    }

    /**
     * Renders the clip's DI through {@code rig} into {@code out}. Blocking (seconds) - call on the I/O
     * executor; progress is {@link #progress()}, {@link #cancel()} stops it.
     */
    public Outcome render(Project project, Clip clip, RigModel rig, Path out) {
        if (!clip.hasDi()) return new Outcome(false, false, "This clip has no DI recording. A DI is only kept for takes recorded with \"Record DI\" switched on.", out, 0, "");
        Path di = project.resolve(clip.diFile);
        if (di == null || !Files.isRegularFile(di)) return new Outcome(false, false, "The DI recording " + clip.diFile + " is missing from the project folder.", out, 0, "");
        if (rig == null) return new Outcome(false, false, "No tone was chosen.", out, 0, "");
        RigModel copy = rig.copy();
        copy.normalise(engine.description());
        try {
            Files.createDirectories(out.getParent());
        } catch (IOException e) {
            return new Outcome(false, false, "The audio folder cannot be created: " + e.getMessage(), out, 0, "");
        }
        int depth = settings.getInt(SettingKeys.RECORDING_BIT_DEPTH, 24);
        OfflineResult r = engine.reamp(di, copy.toEngineJson(engine.description()), out, depth == 16 || depth == 32 ? depth : 24);
        if (!r.ok()) {
            boolean cancelled = "Cancelled".equalsIgnoreCase(r.error());
            return new Outcome(false, cancelled, cancelled ? "Re-amping was cancelled." : "Re-amping failed: " + r.error(), out, 0, "");
        }
        return new Outcome(true, false, "", out, r.seconds(), r.warnings() == null ? "" : r.warnings());
    }

    /**
     * Adds a rendered re-amp to the project as the new active take of the clip's group. Call on the thread
     * that edits the project. Returns the new clip, or null when the source clip no longer exists.
     */
    public Clip addTake(Timeline timeline, String clipId, Outcome outcome, String toneName) {
        if (!outcome.ok()) return null;
        Project project = timeline.project();
        Clip source = project.clip(clipId).orElse(null);
        if (source == null) return null;
        String tone = toneName == null ? "" : toneName;
        String name = (source.name.isBlank() ? "Take" : source.name.replaceAll(" \\(re-amp.*\\)$", "")) + " (re-amp" + (tone.isBlank() ? "" : ": " + tone) + ")";
        return timeline.addTake(clipId, project.relativize(outcome.file()), outcome.seconds(), name, Clip.SOURCE_REAMP, tone);
    }

    /** 0..1 while {@link #render} runs. */
    public float progress() { return engine.offlineProgress(); }

    public void cancel() { engine.cancelOffline(); }
}
