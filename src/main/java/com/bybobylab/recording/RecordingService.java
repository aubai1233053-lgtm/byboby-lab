package com.bybobylab.recording;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.projects.AudioFiles;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.TimeGrid;
import com.bybobylab.timeline.Timeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The rules of recording into a project, free of threads and user interface so that they can be tested:
 * what to ask the engine for ({@link #plan}), and how to turn what the engine reports back into clips on the
 * armed track ({@link #takes}, {@link #place}). {@link Studio} runs the actual start / stop sequence.
 *
 * <p><b>What is recorded.</b> The engine records one source at a time: the device input selected in the
 * audio settings (guitar, a microphone, anything plugged into that input). A normal take is the processed
 * signal (after the live rig) as a stereo file plus - when "record DI" is on - the dry input as a second file
 * with identical timing, linked to the clip for re-amping. A track set to stereo input records device
 * inputs 1+2 as one stereo file without the rig.
 *
 * <p><b>Placement.</b> A take is placed where the engine says its first sample was captured, with the clip's
 * offset into the file set to the round-trip latency so that it lines up with what the player heard
 * (ENGINE_API.md, section 7). The latency is the loopback-measured value when one exists, otherwise the
 * figure the engine reports, plus the user's manual offset. When the transport looped during the take, each
 * pass becomes its own take of one take group.
 */
public final class RecordingService {

    /** Recording is impossible or failed; the message tells the user why and what to do. */
    public static final class RecordingException extends RuntimeException {
        public RecordingException(String message) { super(message); }
    }

    /** Punch-in / punch-out positions in seconds. */
    public record PunchRange(double in, double out) {}

    /**
     * Everything decided before a recording starts.
     *
     * @param audioPath  the file the take's clips will play (processed signal, or the stereo input)
     * @param diPath     the dry DI file recorded alongside, or null
     * @param request    what the engine is asked to do
     * @param loopActive whether the transport cycles (each pass becomes a take)
     */
    public record Plan(String trackId, String trackName, int takeNumber, boolean stereo, Path audioPath, Path diPath, RecordRequest request, boolean loopActive,
                       double loopStart, double loopEnd, boolean punch, double tempo, int beatsPerBar, String tone) {}

    /** Passes shorter than this are not worth a clip. */
    public static final double MIN_TAKE_SECONDS = 0.05;

    private final AudioEngine engine;
    private final SettingsService settings;
    private final Supplier<AudioStatus> status;
    private volatile Supplier<String> toneName = () -> "";

    /** @param status the current device status (normally {@code AudioDeviceService::status}) */
    public RecordingService(AudioEngine engine, SettingsService settings, Supplier<AudioStatus> status) {
        this.engine = engine;
        this.settings = settings;
        this.status = status;
    }

    /** Supplies the name of the live guitar tone, stored with each take for reference. */
    public void setToneNameSupplier(Supplier<String> supplier) { toneName = supplier == null ? () -> "" : supplier; }

    // ------------------------------------------------------------------ settings
    public int bitDepth() {
        int depth = settings.getInt(SettingKeys.RECORDING_BIT_DEPTH, 24);
        return depth == 16 || depth == 32 ? depth : 24;
    }

    public boolean recordDi() { return settings.getBoolean(SettingKeys.RECORDING_RECORD_DI, true); }

    public int countInBars() { return Math.max(0, Math.min(8, settings.getInt(SettingKeys.RECORDING_COUNT_IN_BARS, 1))); }

    public boolean metronome() { return settings.getBoolean(SettingKeys.RECORDING_METRONOME, false); }

    public float metronomeDb() { return (float) settings.getDouble(SettingKeys.RECORDING_METRONOME_DB, -8.0); }

    /**
     * The latency to compensate for a finished take, in seconds: the loopback-measured round trip when there
     * is one, otherwise the engine's figure, plus the manual offset from the recording settings.
     */
    public double latencySeconds(RecordResult result) {
        double measuredMs = settings.getDouble(SettingKeys.AUDIO_MEASURED_LATENCY_MS, -1.0);
        double base = measuredMs > 0.0 ? measuredMs / 1000.0 : Math.max(0.0, result.latencySeconds());
        return base + settings.getDouble(SettingKeys.RECORDING_LATENCY_OFFSET_MS, 0.0) / 1000.0;
    }

    // ------------------------------------------------------------------ planning
    /**
     * Checks that recording is possible and decides files and engine request.
     *
     * @param punch the punch range, or null to record from where the transport is until stopped
     * @throws RecordingException with a clear reason: no project, no armed track, no device, no input, bad punch range
     */
    public Plan plan(Project project, PunchRange punch) {
        if (project == null || project.folder() == null) throw new RecordingException("Open or create a project before recording.");
        Track track = project.armedTrack().orElseThrow(
                () -> new RecordingException("No track is armed. Click the R button of the track you want to record to."));
        AudioStatus s = status.get();
        if (s == null || !s.running()) {
            throw new RecordingException("No audio device is running, so nothing can be recorded. Choose your audio interface in Settings > Audio.");
        }
        if (s.inputChannels() <= 0) {
            throw new RecordingException("The audio device was opened without an input. Select the input of your interface in Settings > Audio to record.");
        }
        if (track.stereoInput && s.inputChannels() < 2) {
            throw new RecordingException("Track '" + track.name + "' is set to stereo input, but the audio device has only one input. Switch the track back to mono input.");
        }
        if (punch != null && !(punch.out() > punch.in() + MIN_TAKE_SECONDS && punch.in() >= 0.0)) {
            throw new RecordingException("The punch range is empty. Select the part of the timeline to replace, or switch Punch off.");
        }
        Path audioDir = project.audioDir();
        try {
            Files.createDirectories(audioDir);
        } catch (IOException e) {
            throw new RecordingException("The project's audio folder cannot be created: " + e.getMessage());
        }
        String base = AudioFiles.safeName(track.name);
        int take = nextTakeNumber(audioDir, base);
        Path audio = audioDir.resolve(String.format(Locale.ROOT, "%s take %02d.wav", base, take));
        Path di = audioDir.resolve(String.format(Locale.ROOT, "%s take %02d DI.wav", base, take));
        boolean wantDi = !track.stereoInput && recordDi();
        int countInBeats = countInBars() * Math.max(1, project.beatsPerBar);
        double in = punch == null ? -1.0 : punch.in(), out = punch == null ? -1.0 : punch.out();
        RecordRequest request = track.stereoInput
                ? new RecordRequest(audio, null, true, bitDepth(), true, countInBeats, in, out)
                : new RecordRequest(wantDi ? di : null, audio, false, bitDepth(), true, countInBeats, in, out);
        return new Plan(track.id, track.name, take, track.stereoInput, audio, wantDi ? di : null, request, project.loop.active(), project.loop.start,
                project.loop.end, punch != null, project.tempo, project.beatsPerBar, track.stereoInput ? "" : toneName.get());
    }

    private static int nextTakeNumber(Path audioDir, String base) {
        Pattern pattern = Pattern.compile(Pattern.quote(base.toLowerCase(Locale.ROOT)) + " take (\\d+)( di)?\\.wav");
        int highest = 0;
        try (Stream<Path> files = Files.list(audioDir)) {
            for (Path f : files.toList()) {
                Matcher m = pattern.matcher(f.getFileName().toString().toLowerCase(Locale.ROOT));
                if (m.matches()) highest = Math.max(highest, Integer.parseInt(m.group(1)));
            }
        } catch (IOException | NumberFormatException e) {
            // an unreadable folder shows up when the engine tries to create the file
        }
        return highest + 1;
    }

    // ------------------------------------------------------------------ placement
    /**
     * The clips for a finished recording, not yet added to the project.
     *
     * <p>Without loop passes: one clip at {@code startSeconds} whose offset is the latency. With passes
     * ({@code wraps}): the first pass starts at {@code startSeconds}, every further pass at the loop start;
     * pass <i>k</i> begins at file offset {@code wraps[k-1] + latency}. All passes form one take group; the
     * active take is the newest pass that covers at least half of the loop (a few stray notes after the last
     * wrap do not replace a complete take), the others are inactive.
     */
    public List<Clip> takes(Project project, Plan plan, RecordResult result) {
        List<Clip> clips = new ArrayList<>();
        double total = result.seconds();
        if (!(total > 0.0)) return clips;
        double latency = latencySeconds(result);
        Path audio = result.processedPath() != null && !plan.stereo() ? result.processedPath() : plan.audioPath();
        if (plan.stereo() && result.diPath() != null) audio = result.diPath();
        Path di = plan.diPath() == null ? null : (result.diPath() != null ? result.diPath() : plan.diPath());
        String file = project.relativize(audio), diFile = di == null ? null : project.relativize(di);

        List<Double> wraps = new ArrayList<>();
        for (Double w : result.wraps()) if (w != null && w > 0.0 && w < total && (wraps.isEmpty() || w > wraps.get(wraps.size() - 1))) wraps.add(w);
        int passes = wraps.size() + 1;
        String group = passes > 1 ? UUID.randomUUID().toString() : null;
        String baseName = String.format(Locale.ROOT, "%s take %d", plan.trackName(), plan.takeNumber());
        for (int k = 0; k < passes; k++) {
            double rawStart = k == 0 ? 0.0 : wraps.get(k - 1);
            double rawEnd = k < wraps.size() ? wraps.get(k) : total;
            double start = k == 0 ? result.startSeconds() : plan.loopStart();
            double offset = rawStart + latency;
            if (offset < 0.0) {  // a negative manual offset larger than the latency: shift the clip later instead
                start -= offset;
                offset = 0.0;
            }
            double end = k < wraps.size() ? Math.min(total, rawEnd + latency) : total;  // the last pass runs to the end of the file
            double length = end - offset;
            if (length < MIN_TAKE_SECONDS) continue;
            Clip c = new Clip();
            c.name = passes > 1 ? baseName + "." + (k + 1) : baseName;
            c.file = file;
            c.diFile = diFile;
            c.start = Math.max(0.0, start);
            c.offset = offset;
            c.length = length;
            c.fileDuration = total;
            c.source = Clip.SOURCE_RECORDING;
            c.tone = plan.tone() == null ? "" : plan.tone();
            c.takeGroup = group;
            c.takeNumber = passes > 1 ? k + 1 : 0;
            c.muted = false;
            clips.add(c);
        }
        if (group != null && clips.size() == 1) {
            clips.get(0).takeGroup = null;
            clips.get(0).takeNumber = 0;
        } else if (clips.size() > 1) {
            double loopLength = Math.max(0.0, plan.loopEnd() - plan.loopStart());
            Clip active = clips.get(clips.size() - 1);
            if (active.length < loopLength * 0.5) active = clips.get(clips.size() - 2);
            for (Clip c : clips) c.muted = c != active;
        }
        return clips;
    }

    /**
     * Adds the takes of a finished recording to the track it was planned for (or, if that track has been
     * deleted meanwhile, to a new track of the same name) as one undoable step.
     *
     * @return the new clips; empty when nothing audible was captured
     * @throws RecordingException when the engine reports that the recording failed (the files, if any, are kept)
     */
    public List<Clip> place(Timeline timeline, Plan plan, RecordResult result) {
        if (result == null || !result.ok()) {
            String error = result == null || result.error() == null || result.error().isBlank() ? "the engine gave no reason" : result.error();
            throw new RecordingException("The recording could not be completed: " + error + filesNote(plan));
        }
        Project project = timeline.project();
        List<Clip> clips = takes(project, plan, result);
        if (clips.isEmpty()) {
            if (result.frames() == 0) {  // nothing was captured at all: do not leave empty files behind
                deleteQuietly(plan.audioPath());
                deleteQuietly(plan.diPath());
            }
            return clips;
        }
        List<Clip> added = new ArrayList<>();
        timeline.compound("Record take", () -> {
            Track track = project.track(plan.trackId()).orElseGet(() -> timeline.addTrack(plan.trackName()));
            added.addAll(timeline.addRecordedTakes(track.id, clips));
        });
        return added;
    }

    /** Seconds of count-in the plan asks for. */
    public static double countInSeconds(Plan plan) { return plan.request().countInBeats() * new TimeGrid(plan.tempo(), plan.beatsPerBar()).secondsPerBeat(); }

    private static String filesNote(Plan plan) {
        return Files.exists(plan.audioPath()) || (plan.diPath() != null && Files.exists(plan.diPath()))
                ? " Whatever was captured is kept in " + plan.audioPath().getParent() + "." : "";
    }

    private static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            if (Files.isRegularFile(file) && Files.size(file) <= 4096) Files.delete(file);
        } catch (IOException ignored) {
            // an empty file left behind is harmless
        }
    }

    AudioEngine engine() { return engine; }
}
