package com.bybobylab.practice;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.app.AppPaths;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.AudioTypes.RecordStartResult;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.Json;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Practice mode: play along to a backing track and record the guitar.
 *
 * <p>The backing track plays through the engine's music path, the guitar through the rig; they only meet
 * at the master bus, so the backing track is never affected by the guitar effects and never ends up in a
 * recording. This service adds what practising needs on top of that: playback speed (with or without
 * pitch preservation), an A-B loop, a metronome, takes recorded independently of the multitrack session,
 * and a history of those takes.
 */
public final class PracticeService {
    private static final Logger LOG = Logger.getLogger(PracticeService.class.getName());
    public static final double MIN_SPEED = 0.5, MAX_SPEED = 1.25;
    static final String KEY_SPEED = "practice.speed", KEY_PRESERVE = "practice.preservePitch", KEY_METRONOME = "practice.metronome",
            KEY_TEMPO = "practice.tempo", KEY_METRONOME_DB = "practice.metronomeDb";

    /** Outcome of {@link #startTake}. */
    public record StartResult(boolean ok, String error) {}

    private final AudioEngine engine;
    private final SettingsService settings;
    private final PracticeTakeRepository repository;
    private final AppExecutors executors;

    private volatile double speed;
    private volatile boolean preservePitch;
    private volatile boolean loopOn;
    private volatile double loopStart, loopEnd;
    private volatile boolean active;  // true while the practice workspace is showing

    // the take being recorded
    private volatile boolean recording;
    private Path backingPath, processedPath, diPath;
    private String backingTitle = "", rigName = "";
    private double backingPosition, takeSpeed = 1.0;
    private long startedAt;

    public PracticeService(AudioEngine engine, SettingsService settings, PracticeTakeRepository repository, AppExecutors executors) {
        this.engine = engine;
        this.settings = settings;
        this.repository = repository;
        this.executors = executors;
        this.speed = clampSpeed(settings.getDouble(KEY_SPEED, 1.0));
        this.preservePitch = settings.getBoolean(KEY_PRESERVE, true);
    }

    // ------------------------------------------------------------------ speed and loop of the backing track
    public double speed() { return speed; }

    public boolean preservePitch() { return preservePitch; }

    public void setSpeed(double rate, boolean keepPitch) {
        speed = clampSpeed(rate);
        preservePitch = keepPitch;
        settings.put(KEY_SPEED, speed);
        settings.put(KEY_PRESERVE, keepPitch);
        if (active) engine.musicSetSpeed((float) speed, keepPitch);
    }

    public boolean loopOn() { return loopOn; }

    public double loopStart() { return loopStart; }

    public double loopEnd() { return loopEnd; }

    /** Sets the A-B loop. A region shorter than a quarter of a second switches the loop off. */
    public void setLoop(boolean on, double startSeconds, double endSeconds) {
        loopStart = Math.max(0, Math.min(startSeconds, endSeconds));
        loopEnd = Math.max(startSeconds, endSeconds);
        loopOn = on && loopEnd - loopStart >= 0.25;
        if (!active) return;
        engine.musicSetLoop(loopOn, loopStart, loopEnd);
        if (loopOn) {
            MusicState s = engine.musicState();
            if (s.position() < loopStart || s.position() >= loopEnd) engine.musicSeek(loopStart);  // a loop only engages from inside
        }
    }

    public void clearLoop() { setLoop(false, 0, 0); }

    /** Applies speed, loop and metronome to the engine: called when the practice workspace is shown and after a device (re)start. */
    public void activate() {
        active = true;
        engine.musicSetSpeed((float) speed, preservePitch);
        engine.musicSetLoop(loopOn, loopStart, loopEnd);
        applyMetronome();
    }

    /** Returns the music player to normal playback: called when the practice workspace is hidden. */
    public void deactivate() {
        active = false;
        engine.musicSetSpeed(1.0f, true);
        engine.musicSetLoop(false, 0, 0);
        engine.setMetronome(false, 4, (float) metronomeDb());
    }

    public boolean isActive() { return active; }

    private static double clampSpeed(double rate) { return Double.isFinite(rate) ? Math.max(MIN_SPEED, Math.min(MAX_SPEED, rate)) : 1.0; }

    // ------------------------------------------------------------------ metronome
    public boolean metronomeOn() { return settings.getBoolean(KEY_METRONOME, false); }

    public double tempo() { return settings.getDouble(KEY_TEMPO, 120.0); }

    public double metronomeDb() { return settings.getDouble(KEY_METRONOME_DB, -8.0); }

    public void setMetronome(boolean on, double bpm, double levelDb) {
        settings.put(KEY_METRONOME, on);
        settings.put(KEY_TEMPO, Math.max(30, Math.min(300, bpm)));
        settings.put(KEY_METRONOME_DB, Math.max(-30, Math.min(6, levelDb)));
        if (active) applyMetronome();
    }

    private void applyMetronome() {
        engine.setTempo((float) tempo());
        engine.setMetronome(metronomeOn(), 4, (float) metronomeDb());
    }

    // ------------------------------------------------------------------ takes
    public Path practiceFolder() { return Path.of(settings.getString(SettingKeys.PRACTICE_FOLDER, AppPaths.defaultPracticeDir().toString())); }

    public boolean recording() { return recording; }

    /** Seconds since the current take started (0 when not recording). */
    public double recordingSeconds() { return recording ? (System.currentTimeMillis() - startedAt) / 1000.0 : 0.0; }

    /**
     * Starts recording the guitar: the processed signal and, if enabled in the settings, the dry DI.
     * The session transport is not involved; the backing track keeps playing through the music path.
     *
     * @param backing      the backing track that is loaded (null when practising without one)
     * @param backingName  display name stored with the take
     * @param currentRig   name of the guitar preset in use, stored with the take
     */
    public CompletableFuture<StartResult> startTake(Path backing, String backingName, String currentRig) {
        return executors.onAudioControl(() -> startTakeNow(backing, backingName, currentRig));
    }

    StartResult startTakeNow(Path backing, String backingName, String currentRig) {
        if (recording) return new StartResult(false, "A take is already being recorded");
        Path folder = practiceFolder();
        try {
            Files.createDirectories(folder);
        } catch (IOException e) {
            return new StartResult(false, "The practice folder cannot be created: " + folder);
        }
        String stem = fileStem(LocalDateTime.now(), backingName);
        Path processed = unique(folder, stem + "_guitar", ".wav");
        Path di = settings.getBoolean(SettingKeys.RECORDING_RECORD_DI, true) ? unique(folder, stem + "_di", ".wav") : null;
        int bits = settings.getInt(SettingKeys.RECORDING_BIT_DEPTH, 24);
        MusicState music = engine.musicState();
        RecordStartResult r = engine.recordStart(new RecordRequest(di, processed, false, bits, false, 0, -1, -1));
        if (!r.ok()) return new StartResult(false, r.error());
        backingPath = backing;
        backingTitle = backingName == null ? "" : backingName;
        rigName = currentRig == null ? "" : currentRig;
        backingPosition = backing == null ? 0.0 : music.position();
        takeSpeed = speed;
        processedPath = processed;
        diPath = di;
        startedAt = System.currentTimeMillis();
        recording = true;
        return new StartResult(true, "");
    }

    /** Stops the take, stores it in the history and returns it (empty if nothing usable was recorded). */
    public CompletableFuture<Optional<PracticeTake>> stopTake() { return executors.onAudioControl(this::stopTakeNow); }

    Optional<PracticeTake> stopTakeNow() {
        if (!recording) return Optional.empty();
        recording = false;
        RecordResult r = engine.recordStop();
        if (!r.ok() || r.seconds() < 0.2) {
            LOG.info("Practice take discarded: " + (r.ok() ? "shorter than 0.2 s" : r.error()));
            deleteQuietly(processedPath);
            deleteQuietly(diPath);
            return Optional.empty();
        }
        if (r.droppedFrames() > 0) LOG.warning(r.droppedFrames() + " frames were dropped while writing the practice take");
        double measured = settings.getDouble(SettingKeys.AUDIO_MEASURED_LATENCY_MS, -1);
        double latency = (measured > 0 ? measured / 1000.0 : r.latencySeconds()) + settings.getDouble(SettingKeys.RECORDING_LATENCY_OFFSET_MS, 0) / 1000.0;
        PracticeTake take = repository.insert(new PracticeTake(0, startedAt, backingTitle, backingPath, backingPosition, takeSpeed, r.seconds(),
                r.processedPath() != null ? r.processedPath() : processedPath, r.diPath() != null ? r.diPath() : diPath, rigName, Math.max(0, latency), ""));
        return Optional.of(take);
    }

    public List<PracticeTake> takes() { return repository.all(); }

    public void setNote(PracticeTake take, String note) { repository.updateNote(take.id(), note); }

    /** Removes a take from the history and, when asked, deletes its audio files. */
    public void deleteTake(PracticeTake take, boolean deleteFiles) {
        repository.delete(take.id());
        if (deleteFiles) {
            deleteQuietly(take.processedPath());
            deleteQuietly(take.diPath());
        }
    }

    /** Whether a take can be replayed against its backing track (same speed as the original, file still there). */
    public static boolean canReviewWithBacking(PracticeTake take) {
        return take.backingPath() != null && Files.isRegularFile(take.backingPath()) && Math.abs(take.speed() - 1.0) < 1.0e-3;
    }

    /**
     * A two-track engine session that replays a take: the take itself (shifted by its latency so it lines up)
     * and - when {@link #canReviewWithBacking} - the backing track from the position it was at during the take.
     * Gains are linear.
     */
    public static String reviewSessionJson(PracticeTake take, double takeGain, double backingGain) {
        ObjectNode root = Json.object();
        ArrayNode tracks = root.putArray("tracks");
        Path audio = take.audiblePath();
        if (audio != null) {
            ObjectNode t = tracks.addObject();
            t.put("gain", takeGain);
            t.put("pan", 0.0);
            ObjectNode clip = t.putArray("clips").addObject();
            clip.put("file", audio.toAbsolutePath().toString());
            clip.put("start", 0.0);
            clip.put("offset", take.latencySeconds());
        }
        if (canReviewWithBacking(take)) {
            ObjectNode t = tracks.addObject();
            t.put("gain", backingGain);
            t.put("pan", 0.0);
            ObjectNode clip = t.putArray("clips").addObject();
            clip.put("file", take.backingPath().toAbsolutePath().toString());
            clip.put("start", 0.0);
            clip.put("offset", Math.max(0.0, take.backingPosition()));
            clip.put("length", take.seconds());
        }
        return root.toString();
    }

    // ------------------------------------------------------------------ file names
    /** "20261202-141530_Artist - Title": timestamp plus a file-system safe form of the backing name. */
    static String fileStem(LocalDateTime time, String backingName) {
        String name = backingName == null ? "" : backingName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (name.length() > 60) name = name.substring(0, 60).trim();
        if (name.isEmpty()) name = "practice";
        return time.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "_" + name;
    }

    private static Path unique(Path folder, String stem, String extension) {
        Path p = folder.resolve(stem + extension);
        for (int i = 2; Files.exists(p); i++) p = folder.resolve(stem + " (" + i + ")" + extension);
        return p;
    }

    private static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.log(Level.FINE, "Could not delete " + file, e);
        }
    }
}
