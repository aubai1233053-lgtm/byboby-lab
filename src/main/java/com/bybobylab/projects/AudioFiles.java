package com.bybobylab.projects;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.FileProbe;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.DoubleConsumer;

/** File-level helpers for the audio that belongs to a project: names, durations, copying, simple WAV writing. */
public final class AudioFiles {
    private AudioFiles() {}

    private static final Set<String> EXTENSIONS = Set.of("wav", "mp3", "flac", "aiff", "aif", "m4a", "aac", "ogg", "wma");
    private static final Set<String> RESERVED = Set.of("con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** True when the file name has one of the audio extensions Byboby-lab can decode. */
    public static boolean isAudioFile(Path file) { return EXTENSIONS.contains(extension(file)); }

    /** Lower-case extension without the dot ("" if none). */
    public static String extension(Path file) {
        String n = file.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot <= 0 ? "" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** File name without its extension. */
    public static String baseName(Path file) {
        String n = file.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot <= 0 ? n : n.substring(0, dot);
    }

    /** Turns any text into a valid Windows file or folder name (never empty). */
    public static String safeName(String text) {
        String s = text == null ? "" : text.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        if (s.length() > 80) s = s.substring(0, 80).trim();
        if (s.isEmpty()) s = "Untitled";
        if (RESERVED.contains(s.toLowerCase(Locale.ROOT))) s = s + " project";
        return s;
    }

    /** {@code dir/base.ext}, or {@code dir/base (2).ext}, ... - the first that does not exist yet. */
    public static Path unique(Path dir, String base, String extension) {
        String ext = extension == null || extension.isEmpty() ? "" : "." + extension;
        Path candidate = dir.resolve(base + ext);
        for (int n = 2; Files.exists(candidate); n++) candidate = dir.resolve(base + " (" + n + ")" + ext);
        return candidate;
    }

    /**
     * Length of an audio file in seconds: asked from the engine (any decodable format), falling back to the
     * WAV header when the engine is unavailable. 0 when the file cannot be read as audio.
     */
    public static double duration(AudioEngine engine, Path file) {
        if (file == null || !Files.isRegularFile(file)) return 0.0;
        try {
            FileProbe probe = engine.probe(file);
            if (probe.ok() && probe.seconds() > 0) return probe.seconds();
        } catch (RuntimeException ignored) {
            // fall through to the header
        }
        return wavDuration(file);
    }

    /** Length of a PCM / float WAV file from its header; 0 when it is not a readable WAV file. */
    public static double wavDuration(Path file) {
        try (SeekableByteChannel ch = Files.newByteChannel(file)) {
            ByteBuffer head = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            if (!fill(ch, head) || head.getInt(0) != 0x46464952 || head.getInt(8) != 0x45564157) return 0.0;  // "RIFF" .. "WAVE"
            int sampleRate = 0, blockAlign = 0;
            ByteBuffer chunk = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            while (true) {
                chunk.clear();
                if (!fill(ch, chunk)) return 0.0;
                int id = chunk.getInt(0);
                long size = chunk.getInt(4) & 0xffffffffL;
                if (id == 0x20746d66) {  // "fmt "
                    ByteBuffer fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                    if (size < 16 || !fill(ch, fmt)) return 0.0;
                    sampleRate = fmt.getInt(4);
                    blockAlign = fmt.getShort(12) & 0xffff;
                    ch.position(ch.position() + (size - 16) + (size & 1));
                } else if (id == 0x61746164) {  // "data"
                    if (sampleRate <= 0 || blockAlign <= 0) return 0.0;
                    long bytes = Math.min(size, ch.size() - ch.position());
                    return (double) (bytes / blockAlign) / sampleRate;
                } else {
                    ch.position(ch.position() + size + (size & 1));
                }
            }
        } catch (IOException | RuntimeException e) {
            return 0.0;
        }
    }

    private static boolean fill(SeekableByteChannel ch, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) if (ch.read(buffer) < 0) return false;
        return true;
    }

    /** Copies a file reporting progress (0..1). The partial target is removed when copying fails. */
    public static void copy(Path source, Path target, DoubleConsumer progress) throws IOException {
        long total = Math.max(1, Files.size(source));
        if (target.getParent() != null) Files.createDirectories(target.getParent());
        try (InputStream in = Files.newInputStream(source); OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[1 << 20];
            long done = 0;
            for (int n; (n = in.read(buffer)) > 0;) {
                out.write(buffer, 0, n);
                done += n;
                if (progress != null) progress.accept(Math.min(1.0, (double) done / total));
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
                // the original failure is the one worth reporting
            }
            throw e;
        }
        if (progress != null) progress.accept(1.0);
    }

    /**
     * Writes 16-bit PCM WAV. {@code channels[c][frame]} are samples in -1..1; all channels have the same length.
     * Used for the generated demo material.
     */
    public static void writeWav16(Path file, float[][] channels, int sampleRate) throws IOException {
        int count = channels.length, frames = channels[0].length;
        int dataBytes = frames * count * 2;
        ByteBuffer b = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[] {'R', 'I', 'F', 'F'}).putInt(36 + dataBytes).put(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
        b.putInt(16).putShort((short) 1).putShort((short) count).putInt(sampleRate).putInt(sampleRate * count * 2).putShort((short) (count * 2)).putShort((short) 16);
        b.put(new byte[] {'d', 'a', 't', 'a'}).putInt(dataBytes);
        for (int i = 0; i < frames; i++) {
            for (float[] channel : channels) {
                float v = Math.max(-1f, Math.min(1f, channel[i]));
                b.putShort((short) Math.round(v * 32767f));
            }
        }
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.write(file, b.array());
    }
}
