package com.bybobylab.testutil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Generates small audio files for tests (no external fixtures needed). */
public final class TestAudio {
    private TestAudio() {}

    /** Writes a 16-bit PCM WAV containing a sine wave. */
    public static Path writeSineWav(Path file, double hz, double amplitude, double seconds, int sampleRate, int channels) throws IOException {
        int frames = (int) Math.round(seconds * sampleRate);
        int dataBytes = frames * channels * 2;
        ByteBuffer b = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + dataBytes).put("WAVE".getBytes());
        b.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) channels).putInt(sampleRate).putInt(sampleRate * channels * 2)
                .putShort((short) (channels * 2)).putShort((short) 16);
        b.put("data".getBytes()).putInt(dataBytes);
        for (int i = 0; i < frames; i++) {
            short v = (short) Math.round(amplitude * 32767.0 * Math.sin(2.0 * Math.PI * hz * i / sampleRate));
            for (int c = 0; c < channels; c++) b.putShort(v);
        }
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.write(file, b.array());
        return file;
    }

    /** One second of 440 Hz stereo at 44.1 kHz - the default "some audio file". */
    public static Path writeTone(Path file) throws IOException { return writeSineWav(file, 440.0, 0.4, 1.0, 44100, 2); }
}
