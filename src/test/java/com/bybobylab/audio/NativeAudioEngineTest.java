package com.bybobylab.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.bybobylab.audio.AudioTypes.BackendInfo;
import com.bybobylab.audio.AudioTypes.FileProbe;
import com.bybobylab.audio.AudioTypes.MusicOpenResult;
import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.audio.AudioTypes.SessionLoadResult;
import com.bybobylab.core.Json;
import com.bybobylab.testutil.TestAudio;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Exercises the real native engine through JNI. Skipped when bybobylab_audio.dll has not been built.
 * No audio device is opened: these tests cover the bridge, file handling and offline processing.
 */
class NativeAudioEngineTest {
    private static NativeAudioEngine engine;

    @BeforeAll
    static void load() {
        assumeTrue(NativeLibrary.load(), "native library not built - run scripts\\build.ps1");
        engine = new NativeAudioEngine();
    }

    @AfterAll
    static void unload() {
        if (engine != null) engine.close();
    }

    @Test
    void liveDescriptionMatchesTheBundledCopy() {
        // if this fails the bundled resource is stale: regenerate it with "bybobylab_tests --describe"
        EngineDescription live = engine.description(), bundled = EngineDescription.bundled();
        assertEquals(Json.write(bundled.effects()), Json.write(live.effects()));
        assertEquals(Json.write(bundled.amp()), Json.write(live.amp()));
        assertEquals(Json.write(bundled.cabinet()), Json.write(live.cabinet()));
        assertEquals(bundled.meters(), live.meters());
    }

    @Test
    void enumeratesBackendsWithoutOpeningAnything() {
        List<BackendInfo> backends = engine.listDevices();
        assertEquals(List.of("asio", "wasapi", "dsound"), backends.stream().map(BackendInfo::id).toList());
        assertEquals("stopped", engine.status().state());
        assertFalse(engine.openDevice(new AudioTypes.DeviceConfig("wasapi", "", "no-such-device-id", false, 0, 0)).ok());
        float[] meters = new float[Meters.COUNT];
        assertEquals(Meters.COUNT, engine.readMeters(meters));
    }

    @Test
    void rigAndCabinetAreValidated() {
        assertEquals("", engine.setRig("{\"slots\":[{\"type\":\"overdrive\",\"params\":{\"drive\":6}},{\"type\":\"reverb\",\"post\":true}],"
                + "\"amp\":{\"enabled\":true,\"model\":3},\"cab\":{\"enabled\":true,\"model\":4}}"));
        assertFalse(engine.setRig("{\"slots\":[{\"type\":\"not-an-effect\"}]}").isEmpty());
        assertFalse(engine.setRig("this is not json").isEmpty());
        assertEquals("", engine.setCabinet("{\"enabled\":true,\"model\":2,\"micPosition\":0.7,\"micDistance\":0.4,\"micType\":1}"));
        assertFalse(engine.setCabinet("{\"enabled\":true,\"irPath\":\"C:/definitely/missing.wav\"}").isEmpty());
        engine.setSlotParam(0, 0, 9.0f);
        engine.setSlotEnabled(1, false);
        engine.setAmpModel(6);
        engine.setAmpParam(0, 8.0f);
    }

    @Test
    void filesWithUnicodePathsAreProbedDecodedAndAnalysed(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("\u0645\u0648\u0633\u064a\u0642\u0649 caf\u00e9 \u97f3\u697d.wav");
        TestAudio.writeSineWav(file, 440.0, 0.5, 2.0, 44100, 2);
        FileProbe probe = engine.probe(file);
        assertTrue(probe.ok(), probe.error());
        assertEquals(44100.0, probe.sampleRate());
        assertEquals(2, probe.channels());
        assertEquals(2.0, probe.seconds(), 0.01);
        float[] peaks = engine.computePeaks(file, 64);
        assertEquals(128, peaks.length);
        assertEquals(0.5, peaks[65], 0.02);
        assertEquals(-0.5, peaks[64], 0.02);
        assertFalse(engine.probe(dir.resolve("missing.flac")).ok());
        assertEquals(0, engine.computePeaks(dir.resolve("missing.flac"), 10).length);
    }

    @Test
    void musicTransportWorksWithoutADevice(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("track.wav");
        TestAudio.writeSineWav(file, 220.0, 0.3, 3.0, 48000, 2);
        MusicOpenResult r = engine.musicOpen(file, false, 1.0);
        assertTrue(r.ok(), r.error());
        assertEquals(3.0, r.seconds(), 0.01);
        MusicState s = engine.musicState();
        assertEquals(MusicState.PAUSED, s.state());
        assertEquals(1.0, s.position(), 0.01);
        assertEquals(3.0, s.duration(), 0.01);
        engine.musicPlay();
        assertTrue(engine.musicState().playing());
        engine.musicSetEq(true, 0f, new float[] {3, 2, 1, 0, 0, 0, 0, 1, 2, 3});
        engine.musicSetSpeed(0.75f, true);
        engine.musicSetLoop(true, 0.5, 1.5);
        engine.musicStop();
        assertEquals(MusicState.STOPPED, engine.musicState().state());
        assertFalse(engine.musicOpen(dir.resolve("nope.mp3"), true, 0).ok());
        engine.musicClose();
    }

    @Test
    void sessionRenderReampAndMp3Export(@TempDir Path dir) throws Exception {
        Path di = dir.resolve("di.wav");
        TestAudio.writeSineWav(di, 196.0, 0.2, 2.0, 48000, 1);
        String session = "{\"tracks\":[{\"gain\":1.0,\"pan\":0.0,\"clips\":[{\"file\":" + Json.write(di.toString()) + ",\"start\":0.5}]}]}";
        SessionLoadResult loaded = engine.sessionLoad(session);
        assertTrue(loaded.ok(), loaded.error());
        assertEquals(2.5, loaded.lengthSeconds(), 0.01);
        assertEquals(2.5, engine.sessionState().length(), 0.01);

        Path mix = dir.resolve("mix.wav");
        OfflineResult render = engine.renderSession(session, mix, 44100, 16, 0, 0);
        assertTrue(render.ok(), render.error());
        assertEquals(2.5, render.seconds(), 0.01);
        assertEquals(44100.0, engine.probe(mix).sampleRate());
        assertEquals(1.0f, engine.offlineProgress());

        Path reamped = dir.resolve("reamped.wav");
        OfflineResult reamp = engine.reamp(di, "{\"slots\":[{\"type\":\"distortion\"}],\"amp\":{\"enabled\":true,\"model\":5},\"cab\":{\"enabled\":true,\"model\":5}}", reamped, 24);
        assertTrue(reamp.ok(), reamp.error());
        assertTrue(engine.probe(reamped).seconds() > 2.0);
        assertEquals(2, engine.probe(reamped).channels());

        Path mp3 = dir.resolve("mix.mp3");
        OfflineResult encoded = engine.exportMp3(mix, mp3, 192);
        assertTrue(encoded.ok(), encoded.error());
        assertTrue(Files.size(mp3) > 10_000 && Files.size(mp3) < Files.size(mix));
        assertEquals(2.5, engine.probe(mp3).seconds(), 0.15);
        assertNotNull(engine.sessionLoad("{\"tracks\":[]}"));
    }

    @Test
    void recordingNeedsARunningDevice(@TempDir Path dir) {
        AudioTypes.RecordStartResult r = engine.recordStart(new AudioTypes.RecordRequest(dir.resolve("di.wav"), null, false, 24, true, 0, -1, -1));
        assertFalse(r.ok());
        assertFalse(r.error().isEmpty());
        assertFalse(engine.recordStop().ok());
        assertEquals(-3.0, engine.latencyTestResultMs());
    }
}
