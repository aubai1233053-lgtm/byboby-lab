package com.bybobylab.guitar;

import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Sample content for demo mode ({@code -Dbybobylab.demo=true}), used to check the interface without real
 * material: two user presets (one of them with a generated impulse response) and a few favourites.
 * Only ever called on an empty preset library, and never in normal use.
 */
final class DemoContent {
    private static final Logger LOG = Logger.getLogger(DemoContent.class.getName());

    private DemoContent() {}

    static void seed(PresetService presets, Path scratchDirectory) {
        if (!presets.userPresets().isEmpty()) return;
        try {
            Preset blues = presets.find(Preset.BUILT_IN_PREFIX + "warm-blues").orElseThrow();
            RigModel mine = blues.rig();
            mine.amp.params.put("gain", 6.5f);
            RigModel.Pedal tremolo = RigModel.newPedal(presets.engineDescription(), "tremolo");
            tremolo.post = true;
            mine.pedals.add(1, tremolo);  // after the amplifier, in front of the reverb
            Preset saved = presets.create("Sunday Blues (demo)", "Blues", "Demo content: the Warm Blues preset with more gain and a tremolo.",
                    List.of("demo", "tremolo"), mine);
            presets.setFavourite(saved.id(), true);

            Path ir = writeDemoImpulseResponse(scratchDirectory.resolve("Demo Cabinet IR.wav"));
            RigModel clean = presets.find(Preset.BUILT_IN_PREFIX + "clean-studio").orElseThrow().rig();
            clean.cab.irPath = presets.importImpulseResponse(ir).toString();
            Files.deleteIfExists(ir);
            presets.create("IR Clean (demo)", "Clean", "Demo content: Clean Studio through a generated impulse response instead of a built-in cabinet.",
                    List.of("demo", "impulse response"), clean);

            presets.setFavourite(Preset.BUILT_IN_PREFIX + "lead-sustain", true);
            presets.setFavourite(Preset.BUILT_IN_PREFIX + "ambient-guitar", true);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Demo presets could not be created", e);
        }
    }

    /** A synthetic "cabinet": a few damped resonances plus a short filtered noise burst, 0.2 s, 48 kHz mono, 16 bit. */
    static Path writeDemoImpulseResponse(Path file) throws IOException {
        int rate = 48000, frames = rate / 5;
        double[] hz = {110, 240, 900, 2400, 3600}, gain = {0.5, 0.7, 0.45, 0.6, 0.3}, decay = {55, 90, 160, 260, 420};
        Random noise = new Random(42);
        double[] samples = new double[frames];
        double low = 0, peak = 0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) rate, v = 0;
            for (int k = 0; k < hz.length; k++) v += gain[k] * Math.exp(-decay[k] * t) * Math.sin(2 * Math.PI * hz[k] * t);
            low += 0.35 * ((noise.nextDouble() * 2 - 1) - low);
            v += 0.6 * low * Math.exp(-380 * t);
            samples[i] = v;
            peak = Math.max(peak, Math.abs(v));
        }
        ByteBuffer b = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + frames * 2).put("WAVE".getBytes());
        b.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes()).putInt(frames * 2);
        for (double s : samples) b.putShort((short) Math.round(s / peak * 0.9 * 32767));
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.write(file, b.array());
        return file;
    }
}
