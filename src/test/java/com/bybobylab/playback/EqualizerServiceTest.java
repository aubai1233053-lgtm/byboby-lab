package com.bybobylab.playback;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.library.MusicFixture;
import com.bybobylab.settings.SettingKeys;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Equalizer state, presets, their serialisation, and exactly what is sent to the engine. */
class EqualizerServiceTest {

    /** The arguments of one {@code musicSetEq} call. */
    private record Sent(boolean enabled, float preampDb, float[] gainsDb) {}

    private static AudioEngine recording(MusicFixture f, List<Sent> sent) {
        return MusicFixture.intercept(f.engine, "musicSetEq", args -> {
            sent.add(new Sent((Boolean) args[0], (Float) args[1], ((float[]) args[2]).clone()));
            return null;
        });
    }

    @Test
    void everyChangeIsSentToTheEngineAndStored(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Sent> sent = new ArrayList<>();
            EqualizerService eq = f.equalizer(recording(f, sent));
            assertEquals(10, eq.bandCount());
            assertEquals(31.25f, eq.frequencies().get(0), 1e-6f);
            assertFalse(eq.enabled());
            assertEquals(EqualizerService.FLAT, eq.presetName());
            int[] notified = {0};
            eq.addListener(() -> notified[0]++);

            eq.setEnabled(true);
            eq.setGain(0, 6.0);
            eq.setGain(9, -30.0);   // limited to the engine's range
            eq.setPreampDb(-4.5);
            eq.setGain(42, 3.0);    // no such band: ignored
            eq.setEnabled(true);    // unchanged: nothing sent

            assertEquals(4, sent.size());
            assertEquals(4, notified[0]);
            Sent last = sent.get(sent.size() - 1);
            assertTrue(last.enabled());
            assertEquals(-4.5f, last.preampDb(), 1e-6f);
            assertArrayEquals(new float[] {6, 0, 0, 0, 0, 0, 0, 0, 0, -12}, last.gainsDb(), 1e-6f);
            assertEquals(EqualizerService.CUSTOM, eq.presetName());

            assertTrue(f.settings.getBoolean(SettingKeys.PLAYBACK_EQ_ENABLED, false));
            assertEquals("6.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,-12.0", f.settings.getString(SettingKeys.PLAYBACK_EQ_GAINS, ""));
            assertEquals(-4.5, f.settings.getDouble(SettingKeys.PLAYBACK_EQ_PREAMP, 0), 1e-9);
            assertEquals("Custom", f.settings.getString(SettingKeys.PLAYBACK_EQ_PRESET, ""));

            // a new service (next start of the application) continues with the stored state and can re-send it
            List<Sent> afterRestart = new ArrayList<>();
            EqualizerService restarted = f.equalizer(recording(f, afterRestart));
            assertTrue(restarted.enabled());
            assertEquals(6.0, restarted.gain(0), 1e-9);
            assertEquals(-12.0, restarted.gain(9), 1e-9);
            assertEquals(-4.5, restarted.preampDb(), 1e-9);
            assertTrue(afterRestart.isEmpty());
            restarted.sendToEngine();   // what the module does on EngineStarted
            assertEquals(1, afterRestart.size());
            assertArrayEquals(last.gainsDb(), afterRestart.get(0).gainsDb(), 1e-6f);
            assertTrue(f.engine.calls().contains("musicSetEq"));
        }
    }

    @Test
    void factoryPresetsAreCompleteDistinctAndWithinRange(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Sent> sent = new ArrayList<>();
            EqualizerService eq = f.equalizer(recording(f, sent));
            List<String> names = EqualizerService.BUILT_IN.stream().map(EqPreset::name).toList();
            assertEquals(List.of("Flat", "Rock", "Metal", "Jazz", "Classical", "Pop", "Bass Boost", "Vocal", "Acoustic"), names);
            Set<String> curves = new HashSet<>();
            for (EqPreset preset : EqualizerService.BUILT_IN) {
                assertTrue(preset.builtIn());
                assertEquals(10, preset.gainsDb().size(), preset.name());
                for (double g : preset.gainsDb()) assertTrue(Math.abs(g) <= EqualizerService.MAX_GAIN_DB, preset.name());
                assertTrue(curves.add(EqPreset.formatGains(preset.gains(10))), preset.name() + " duplicates another curve");
                // boosted curves come with a lowered preamp so that they do not clip
                double peak = preset.gainsDb().stream().mapToDouble(Double::doubleValue).max().orElse(0);
                assertTrue(preset.preampDb() <= 0 && (peak < 3 || preset.preampDb() < 0), preset.name());
            }
            eq.applyPreset("bass boost");   // names are matched without regard to case
            assertEquals("Bass Boost", eq.presetName());
            Sent last = sent.get(sent.size() - 1);
            assertArrayEquals(new float[] {7, 6, 4.5f, 2.5f, 0.5f, 0, 0, 0, 0, 0}, last.gainsDb(), 1e-6f);
            assertEquals(-5.0f, last.preampDb(), 1e-6f);
            assertEquals("Bass Boost", f.settings.getString(SettingKeys.PLAYBACK_EQ_PRESET, ""));

            eq.reset();
            assertEquals("Flat", eq.presetName());
            assertArrayEquals(new double[10], eq.gains(), 1e-9);
            assertEquals(0.0, eq.preampDb(), 1e-9);
            assertThrows(IllegalArgumentException.class, () -> eq.applyPreset("Polka"));
        }
    }

    @Test
    void userPresetsCanBeSavedRenamedDeletedAndSurviveARestart(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            EqualizerService eq = f.equalizer(f.engine);
            eq.applyPreset("Rock");
            eq.setGain(3, 2.5);
            eq.setPreampDb(-1.5);
            EqPreset saved = eq.saveUserPreset("  My Room ");
            assertEquals("My Room", saved.name());
            assertFalse(saved.builtIn());
            assertEquals("My Room", eq.presetName());
            assertEquals(10, eq.presets().size());
            assertEquals("My Room", eq.presets().get(9).name(), "user presets follow the factory presets");

            for (String bad : new String[] {"", "  ", "Custom", "rock", "FLAT"}) assertThrows(IllegalArgumentException.class, () -> eq.saveUserPreset(bad), bad);

            // saving under the same name replaces the curve instead of adding a second preset
            eq.setGain(0, -6.0);
            eq.saveUserPreset("my room");
            assertEquals(10, eq.presets().size());
            assertEquals(-6.0, eq.preset("My Room").orElseThrow().gainsDb().get(0), 1e-9);

            eq.reset();
            EqualizerService restarted = f.equalizer(f.engine);
            restarted.applyPreset("My Room");
            assertEquals(2.5, restarted.gain(3), 1e-9);
            assertEquals(-6.0, restarted.gain(0), 1e-9);
            assertEquals(-1.5, restarted.preampDb(), 1e-9);

            restarted.saveUserPreset("Second");
            assertThrows(IllegalArgumentException.class, () -> restarted.renameUserPreset("My Room", "second"));
            assertThrows(IllegalArgumentException.class, () -> restarted.renameUserPreset("Rock", "Harder Rock"), "factory presets cannot be renamed");
            assertThrows(IllegalArgumentException.class, () -> restarted.deleteUserPreset("Jazz"), "factory presets cannot be deleted");
            restarted.applyPreset("My Room");
            restarted.renameUserPreset("My Room", "Studio");
            assertEquals("Studio", restarted.presetName());
            assertTrue(restarted.preset("My Room").isEmpty());
            restarted.deleteUserPreset("Studio");
            assertEquals(EqualizerService.CUSTOM, restarted.presetName(), "the curve stays, only its name is gone");
            assertEquals(2.5, restarted.gain(3), 1e-9);
            assertEquals(List.of("Second"), restarted.presets().stream().filter(p -> !p.builtIn()).map(EqPreset::name).toList());
        }
    }

    @Test
    void gainsAreSerialisedRobustly() {
        assertEquals("1.5,-2.0,0.0", EqPreset.formatGains(new double[] {1.5, -2.0, 0.04}));
        assertArrayEquals(new double[] {1.5, -2.0, 0.0, 0.0}, EqPreset.parseGains("1.5, -2.0", 4, 12), 1e-9);
        assertArrayEquals(new double[] {12.0, -12.0, 0.0}, EqPreset.parseGains("99,-99,abc,7", 3, 12), 1e-9);
        assertArrayEquals(new double[3], EqPreset.parseGains(null, 3, 12), 1e-9);
        assertArrayEquals(new double[3], EqPreset.parseGains("NaN,Infinity,", 3, 12), 1e-9);
        double[] gains = {-12, -7.5, -3, 0, 0.5, 3, 4.5, 7, 9.5, 12};
        assertArrayEquals(gains, EqPreset.parseGains(EqPreset.formatGains(gains), 10, 12), 1e-9);
    }

    @Test
    void adoptsEqSettingsWrittenElsewhere(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Sent> sent = new ArrayList<>();
            EqualizerService eq = f.equalizer(recording(f, sent));
            f.settings.put(SettingKeys.PLAYBACK_EQ_GAINS, "3.0,3.0,0,0,0,0,0,0,0,0");
            f.settings.put(SettingKeys.PLAYBACK_EQ_ENABLED, true);
            assertTrue(eq.enabled());
            assertEquals(3.0, eq.gain(1), 1e-9);
            assertTrue(sent.get(sent.size() - 1).enabled());
            assertEquals(3.0f, sent.get(sent.size() - 1).gainsDb()[0], 1e-6f);
            eq.close();
            f.settings.put(SettingKeys.PLAYBACK_EQ_ENABLED, false);
            assertTrue(eq.enabled(), "a closed service no longer follows the settings");
        }
    }
}
