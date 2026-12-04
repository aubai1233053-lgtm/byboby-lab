package com.bybobylab.export;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.projects.AudioFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Mixdown of a project to audio files: a WAV render of the session through the engine's own mixer
 * ({@code renderSession}) and / or an MP3 made from that render ({@code exportMp3}).
 *
 * <p>{@link #export} blocks for as long as the render takes - call it on the I/O executor. While it runs,
 * {@link #progress()} reports 0..1 across all steps and {@link #cancel()} stops it; a cancelled or failed
 * export leaves no partial files behind.
 *
 * <p>The MP3 encoder accepts 44.1 and 48 kHz. When the WAV is rendered at another rate (or no WAV is
 * wanted) the MP3 is encoded from a temporary 48 kHz render that is deleted afterwards.
 */
public final class ExportService {
    /** Sample-rate choices: 0 = the rate of the audio device (the rate the project plays at). */
    public static final List<Integer> SAMPLE_RATES = List.of(0, 44100, 48000);
    public static final List<Integer> BIT_DEPTHS = List.of(16, 24, 32);
    public static final List<Integer> MP3_BITRATES = List.of(128, 160, 192, 256, 320);

    /**
     * What to export.
     *
     * @param sessionJson  the engine session to render (see {@code SessionBuilder})
     * @param wavFile      target WAV, or null for no WAV
     * @param mp3File      target MP3, or null for no MP3
     * @param bitDepth     16, 24 or 32 (float) for the WAV
     * @param sampleRate   0 (device rate), 44100 or 48000 for the WAV
     * @param mp3Kbps      MP3 bit rate
     * @param startSeconds start of the range
     * @param endSeconds   end of the range; 0 (with start 0) renders the whole project including effect tails
     */
    public record Request(String sessionJson, Path wavFile, Path mp3File, int bitDepth, int sampleRate, int mp3Kbps, double startSeconds, double endSeconds) {}

    /** Outcome of an export; {@code wav} / {@code mp3} are the files that were written (null when not requested). */
    public record Result(boolean ok, boolean cancelled, String error, Path wav, Path mp3, double seconds, String warnings) {
        static Result failed(String error) { return new Result(false, false, error, null, null, 0, ""); }

        static Result cancelledResult() { return new Result(false, true, "The export was cancelled.", null, null, 0, ""); }
    }

    private final AudioEngine engine;
    private volatile boolean cancelRequested;
    private volatile int steps = 1, step;
    private volatile boolean running;

    public ExportService(AudioEngine engine) { this.engine = engine; }

    /** Overall progress 0..1 of the export in progress. */
    public float progress() {
        if (!running) return 0f;
        return Math.max(0f, Math.min(1f, (step + Math.max(0f, Math.min(1f, engine.offlineProgress()))) / steps));
    }

    public boolean running() { return running; }

    /** Asks the running export to stop. */
    public void cancel() {
        cancelRequested = true;
        engine.cancelOffline();
    }

    /** {@code dir/name.ext}, numbered if a file of that name exists already. */
    public static Path uniqueTarget(Path dir, String name, String extension) { return AudioFiles.unique(dir, AudioFiles.safeName(name), extension); }

    /** Runs the export. Blocking. Never throws for an engine or file problem - see {@link Result#error()}. */
    public synchronized Result export(Request request) {
        if (request.wavFile() == null && request.mp3File() == null) return Result.failed("Choose at least one format to export.");
        if (request.endSeconds() != 0.0 && !(request.endSeconds() > request.startSeconds())) return Result.failed("The export range is empty.");
        int depth = BIT_DEPTHS.contains(request.bitDepth()) ? request.bitDepth() : 24;
        int rate = SAMPLE_RATES.contains(request.sampleRate()) ? request.sampleRate() : 0;
        cancelRequested = false;
        step = 0;
        steps = (request.wavFile() != null ? 1 : 0) + (request.mp3File() != null ? 2 : 0);  // a separate render for the MP3 is assumed until known otherwise
        running = true;
        Path temp = null;
        boolean wavWritten = false, mp3Attempted = false, success = false, keepWav = false;
        try {
            for (Path target : new Path[] {request.wavFile(), request.mp3File()}) {
                if (target != null && target.toAbsolutePath().getParent() != null) Files.createDirectories(target.toAbsolutePath().getParent());
            }
            double seconds = 0;
            String warnings = "";
            Path mp3Source = null;
            if (request.wavFile() != null) {
                OfflineResult r = engine.renderSession(request.sessionJson(), request.wavFile(), rate, depth, request.startSeconds(), request.endSeconds());
                if (!r.ok()) return cancelRequested || isCancelled(r) ? Result.cancelledResult() : Result.failed("The mixdown failed: " + r.error());
                wavWritten = true;
                seconds = r.seconds();
                warnings = r.warnings() == null ? "" : r.warnings();
                step++;
                if (r.sampleRate() == 44100.0 || r.sampleRate() == 48000.0) {
                    mp3Source = request.wavFile();
                    if (request.mp3File() != null) steps = 2;
                }
            }
            if (request.mp3File() != null) {
                if (cancelRequested) return Result.cancelledResult();
                if (mp3Source == null) {
                    temp = request.mp3File().resolveSibling("." + AudioFiles.baseName(request.mp3File()) + ".render.wav");
                    OfflineResult r = engine.renderSession(request.sessionJson(), temp, 48000, 24, request.startSeconds(), request.endSeconds());
                    if (!r.ok()) return cancelRequested || isCancelled(r) ? Result.cancelledResult() : Result.failed("The mixdown failed: " + r.error());
                    seconds = r.seconds();
                    if (warnings.isEmpty() && r.warnings() != null) warnings = r.warnings();
                    mp3Source = temp;
                    step++;
                }
                if (cancelRequested) return Result.cancelledResult();
                mp3Attempted = true;
                OfflineResult mp3 = engine.exportMp3(mp3Source, request.mp3File(), request.mp3Kbps() > 0 ? request.mp3Kbps() : 192);
                if (!mp3.ok()) {
                    if (cancelRequested || isCancelled(mp3)) return Result.cancelledResult();
                    keepWav = wavWritten;  // the mixdown itself is fine: do not throw it away because the encoder failed
                    return new Result(false, false, "MP3 encoding failed: " + mp3.error() + (wavWritten ? " The WAV file was exported." : ""),
                            wavWritten ? request.wavFile() : null, null, seconds, warnings);
                }
                step++;
            }
            success = true;
            return new Result(true, false, "", request.wavFile(), request.mp3File(), seconds, warnings);
        } catch (IOException | RuntimeException e) {
            return Result.failed("The export failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        } finally {
            running = false;
            delete(temp);
            if (!success) {  // after a failure or a cancel nothing half-finished stays behind
                if (wavWritten && !keepWav) delete(request.wavFile());
                if (mp3Attempted) delete(request.mp3File());
            }
        }
    }

    private static boolean isCancelled(OfflineResult r) { return r.error() != null && r.error().toLowerCase().contains("cancel"); }

    private static void delete(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // nothing more can be done about a file that cannot be removed
        }
    }
}
