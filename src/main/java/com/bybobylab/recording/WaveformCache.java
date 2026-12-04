package com.bybobylab.recording;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.FileProbe;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Waveform overviews for the timeline: real peak data computed by the engine ({@code computePeaks}), never
 * on the calling thread.
 *
 * <p>{@link #get} answers at once from memory, or returns null and starts loading in the background -
 * first from the on-disk cache ({@code cache\peaks}, keyed by path, size and modification time, so a changed
 * file is analysed again), otherwise by decoding the file. Listeners are told when a waveform arrives so the
 * view can repaint. Each waveform keeps a pyramid of reduced resolutions, which makes drawing cheap at any
 * zoom.
 */
public final class WaveformCache {
    private static final Logger LOG = Logger.getLogger(WaveformCache.class.getName());
    private static final int MAGIC = 0x534e504b, VERSION = 1;
    private static final int MIN_BUCKETS = 512, MAX_BUCKETS = 1 << 16;
    private static final double BUCKETS_PER_SECOND = 400.0;

    /** Minimum / maximum sample values over time for one file, at several resolutions. */
    public static final class Waveform {
        private final double seconds;
        private final float[][] min, max;  // [level][bucket]; each level has a quarter of the buckets of the one before

        Waveform(double seconds, float[] interleavedMinMax) {
            this.seconds = seconds;
            int n = interleavedMinMax.length / 2;
            List<float[]> mins = new ArrayList<>(), maxs = new ArrayList<>();
            float[] lo = new float[n], hi = new float[n];
            for (int i = 0; i < n; i++) {
                lo[i] = interleavedMinMax[i * 2];
                hi[i] = interleavedMinMax[i * 2 + 1];
            }
            mins.add(lo);
            maxs.add(hi);
            while (lo.length >= 256) {
                int m = (lo.length + 3) / 4;
                float[] lo2 = new float[m], hi2 = new float[m];
                for (int i = 0; i < m; i++) {
                    float a = Float.MAX_VALUE, b = -Float.MAX_VALUE;
                    for (int j = i * 4; j < Math.min(lo.length, i * 4 + 4); j++) {
                        a = Math.min(a, lo[j]);
                        b = Math.max(b, hi[j]);
                    }
                    lo2[i] = a;
                    hi2[i] = b;
                }
                mins.add(lo2);
                maxs.add(hi2);
                lo = lo2;
                hi = hi2;
            }
            min = mins.toArray(new float[0][]);
            max = maxs.toArray(new float[0][]);
        }

        /** Duration of the file in seconds. */
        public double seconds() { return seconds; }

        /** Number of buckets at full resolution. */
        public int buckets() { return min[0].length; }

        /**
         * Lowest and highest sample value between two times of the file, written to {@code out[0]} and
         * {@code out[1]}. Returns false when the range lies outside the file.
         */
        public boolean range(double fromSeconds, double toSeconds, float[] out) {
            if (seconds <= 0.0 || toSeconds <= 0.0 || fromSeconds >= seconds) return false;
            double perSecond = min[0].length / seconds;
            double wanted = Math.max(0.0, toSeconds - fromSeconds) * perSecond;
            int level = 0;
            while (level < min.length - 1 && wanted > 4.0) {
                wanted /= 4.0;
                perSecond /= 4.0;
                level++;
            }
            float[] lo = min[level], hi = max[level];
            int i0 = Math.max(0, Math.min(lo.length - 1, (int) Math.floor(fromSeconds * perSecond)));
            int i1 = Math.max(i0 + 1, Math.min(lo.length, (int) Math.ceil(toSeconds * perSecond)));
            float a = Float.MAX_VALUE, b = -Float.MAX_VALUE;
            for (int i = i0; i < i1; i++) {
                a = Math.min(a, lo[i]);
                b = Math.max(b, hi[i]);
            }
            out[0] = a;
            out[1] = b;
            return true;
        }
    }

    private static final Waveform UNREADABLE = new Waveform(0.0, new float[2]);

    private final AudioEngine engine;
    private final ExecutorService io;
    private final Path cacheDir;
    private final Map<String, Waveform> loaded = new ConcurrentHashMap<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** @param cacheDir where overviews are stored between runs ({@code AppPaths.peaksCache()}); null disables the disk cache */
    public WaveformCache(AudioEngine engine, ExecutorService io, Path cacheDir) {
        this.engine = engine;
        this.io = io;
        this.cacheDir = cacheDir;
    }

    /** Runs {@code listener} (on a worker thread) every time a waveform finishes loading. */
    public Runnable addListener(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /**
     * The waveform of a file if it is already in memory; otherwise null, and loading starts in the background.
     * Safe to call at display rate. Unreadable files are remembered and not tried again.
     */
    public Waveform get(Path file) {
        if (file == null) return null;
        String key = file.toString();
        Waveform w = loaded.get(key);
        if (w != null) return w == UNREADABLE ? null : w;
        if (pending.add(key)) {
            try {
                io.execute(() -> {
                    try {
                        loaded.put(key, loadOrUnreadable(file));
                    } finally {
                        pending.remove(key);
                    }
                    for (Runnable l : listeners) l.run();
                });
            } catch (RejectedExecutionException e) {
                pending.remove(key);  // shutting down
            }
        }
        return null;
    }

    /** True when loading was tried and the file is missing or cannot be decoded ("media offline"). */
    public boolean unreadable(Path file) { return file != null && loaded.get(file.toString()) == UNREADABLE; }

    /** Loads a waveform on the calling thread (blocking); null when the file cannot be read. */
    public Waveform loadNow(Path file) {
        Waveform w = loadOrUnreadable(file);
        loaded.put(file.toString(), w);
        return w == UNREADABLE ? null : w;
    }

    /** Forgets a file (after it was replaced or deleted). */
    public void invalidate(Path file) { if (file != null) loaded.remove(file.toString()); }

    private Waveform loadOrUnreadable(Path file) {
        try {
            Waveform w = load(file);
            return w == null ? UNREADABLE : w;
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "No waveform for " + file, e);
            return UNREADABLE;
        }
    }

    private Waveform load(Path file) {
        if (!Files.isRegularFile(file)) return null;
        Path cached = cacheFile(file);
        Waveform fromDisk = readCache(cached);
        if (fromDisk != null) return fromDisk;
        FileProbe probe = engine.probe(file);
        if (!probe.ok() || !(probe.seconds() > 0.0)) return null;
        int buckets = (int) Math.max(MIN_BUCKETS, Math.min(MAX_BUCKETS, Math.ceil(probe.seconds() * BUCKETS_PER_SECOND)));
        float[] peaks = engine.computePeaks(file, buckets);
        if (peaks == null || peaks.length < 2) return null;
        writeCache(cached, probe.seconds(), peaks);
        return new Waveform(probe.seconds(), peaks);
    }

    private Path cacheFile(Path file) {
        if (cacheDir == null) return null;
        try {
            String identity = file.toAbsolutePath().normalize() + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis();
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(identity.getBytes(StandardCharsets.UTF_8));
            return cacheDir.resolve(HexFormat.of().formatHex(hash) + ".peaks");
        } catch (IOException | NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static Waveform readCache(Path cached) {
        if (cached == null || !Files.isRegularFile(cached)) return null;
        try {
            ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(cached));
            if (b.remaining() < 20 || b.getInt() != MAGIC || b.getInt() != VERSION) return null;
            double seconds = b.getDouble();
            int values = b.getInt();
            if (values < 2 || values > MAX_BUCKETS * 2 || b.remaining() != values * 4 || !(seconds > 0.0)) return null;
            float[] peaks = new float[values];
            b.asFloatBuffer().get(peaks);
            return new Waveform(seconds, peaks);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeCache(Path cached, double seconds, float[] peaks) {
        if (cached == null) return;
        try {
            ByteBuffer b = ByteBuffer.allocate(20 + peaks.length * 4);
            b.putInt(MAGIC).putInt(VERSION).putDouble(seconds).putInt(peaks.length);
            b.asFloatBuffer().put(peaks);
            Files.createDirectories(cached.getParent());
            Path temp = cached.resolveSibling(cached.getFileName() + ".tmp" + Thread.currentThread().threadId());
            Files.write(temp, b.array());
            Files.move(temp, cached, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.FINE, "The waveform cache could not be written", e);
        }
    }
}
