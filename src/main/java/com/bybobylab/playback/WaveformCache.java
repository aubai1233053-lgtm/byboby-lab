package com.bybobylab.playback;

import com.bybobylab.audio.AudioEngine;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Logger;

/**
 * Waveform overviews (min/max peak pairs) of audio files for the seek bar. Computing one means decoding the
 * whole file, so it runs on the I/O executor and the result is cached on disk in the peaks cache folder,
 * keyed by path, size and modification time.
 */
public final class WaveformCache {
    /** Number of (min, max) pairs per overview. */
    public static final int BUCKETS = 1200;

    private static final Logger LOG = Logger.getLogger(WaveformCache.class.getName());

    private final AudioEngine engine;
    private final Path directory;
    private final ExecutorService io;
    private final Map<Path, CompletableFuture<float[]>> running = new ConcurrentHashMap<>();

    public WaveformCache(AudioEngine engine, Path directory, ExecutorService io) {
        this.engine = engine;
        this.directory = directory;
        this.io = io;
    }

    /**
     * The overview of {@code file}: {@code BUCKETS * 2} values (min, max, min, max ...) in -1..1. Completes
     * with an empty array when the file cannot be decoded (missing file, engine unavailable). Never fails.
     */
    public CompletableFuture<float[]> peaks(Path file) {
        CompletableFuture<float[]> future = new CompletableFuture<>();
        CompletableFuture<float[]> alreadyRunning = running.putIfAbsent(file, future);
        if (alreadyRunning != null) return alreadyRunning;
        try {
            io.execute(() -> {
                try {
                    future.complete(load(file));
                } catch (RuntimeException e) {
                    LOG.warning("Waveform overview failed for " + file + ": " + e.getMessage());
                    future.complete(new float[0]);
                } finally {
                    running.remove(file);
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            running.remove(file);
            future.complete(new float[0]);
        }
        return future;
    }

    private float[] load(Path file) {
        if (!Files.isRegularFile(file)) return new float[0];
        Path cached = null;
        try {
            cached = directory.resolve(cacheName(file));
            if (Files.isRegularFile(cached)) {
                ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(cached));
                if (data.remaining() == BUCKETS * 2 * Float.BYTES) {
                    float[] peaks = new float[BUCKETS * 2];
                    data.asFloatBuffer().get(peaks);
                    return peaks;
                }
            }
        } catch (IOException e) {
            LOG.fine(() -> "Peak cache unreadable for " + file + ": " + e.getMessage());
        }
        float[] peaks = engine.computePeaks(file, BUCKETS);
        if (peaks == null || peaks.length != BUCKETS * 2) return new float[0];
        if (cached != null) {
            try {
                Files.createDirectories(directory);
                ByteBuffer data = ByteBuffer.allocate(peaks.length * Float.BYTES);
                data.asFloatBuffer().put(peaks);
                Path temp = Files.createTempFile(directory, "peaks", ".tmp");
                Files.write(temp, data.array());
                Files.move(temp, cached, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                LOG.fine(() -> "Could not cache the peaks of " + file + ": " + e.getMessage());
            }
        }
        return peaks;
    }

    private static String cacheName(Path file) throws IOException {
        String identity = file.toAbsolutePath().normalize() + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12) + ".peaks";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is not available", e);
        }
    }
}
