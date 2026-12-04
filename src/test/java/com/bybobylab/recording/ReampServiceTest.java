package com.bybobylab.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.AudioTypes.FileProbe;
import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.ReampService.Outcome;
import com.bybobylab.recording.WaveformCache.Waveform;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.testutil.TestAudio;
import com.bybobylab.timeline.Timeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Re-amping a take from its DI, and the waveform cache, against a scripted engine. */
class ReampServiceTest {
    private static final EngineDescription D = EngineDescription.bundled();
    private EngineStub stub;
    private Database db;
    private SettingsService settings;
    private ReampService reamp;
    private Project project;
    private Timeline timeline;
    private Track guitar;
    private Clip take;

    @BeforeEach
    void setUp(@TempDir Path dir) throws IOException {
        stub = new EngineStub();
        db = Database.inMemory();
        db.migrate(SettingsService.MIGRATIONS);
        settings = new SettingsService(db, null);
        reamp = new ReampService(stub.engine, settings);
        project = new Project();
        project.setFolder(dir.resolve("Song"));
        timeline = new Timeline(project);
        guitar = timeline.addTrack("Guitar");
        TestAudio.writeSineWav(project.audioDir().resolve("Guitar take 01.wav"), 196, 0.3, 6.0, 48000, 2);
        TestAudio.writeSineWav(project.audioDir().resolve("Guitar take 01 DI.wav"), 196, 0.3, 6.0, 48000, 1);
        Clip c = new Clip();
        c.name = "Guitar take 1";
        c.file = "audio/Guitar take 01.wav";
        c.diFile = "audio/Guitar take 01 DI.wav";
        c.start = 4.0;
        c.offset = 0.012;
        c.length = 5.0;
        c.fileDuration = 6.0;
        c.source = Clip.SOURCE_RECORDING;
        take = timeline.addClip(guitar.id, c);
        stub.on("reamp", a -> {
            try {
                Files.write((Path) a[2], new byte[2000]);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return new OfflineResult(true, "", (Path) a[2], 8.5, 48000.0, "");
        });
    }

    @AfterEach
    void tearDown() { db.close(); }

    @Test
    void rendersTheDiThroughTheChosenRigAndAddsItAsANewTake() {
        RigModel rig = RigModel.defaultRig(D);
        rig.pedals.add(RigModel.newPedal(D, "distortion"));
        rig.amp.model = "highgain";
        settings.put(SettingKeys.RECORDING_BIT_DEPTH, 32);
        Path out = reamp.targetFor(project, take, "High Gain: Lead");
        assertEquals(project.audioDir().resolve("Guitar take 1 reamp High Gain Lead.wav"), out);

        Outcome outcome = reamp.render(project, take, rig, out);
        assertTrue(outcome.ok(), outcome.error());
        assertEquals(8.5, outcome.seconds());
        EngineStub.Call call = stub.last("reamp");
        assertEquals(project.audioDir().resolve("Guitar take 01 DI.wav"), call.arg(0), "the dry DI is the input, not the processed take");
        JsonNode engineRig = Json.parse((String) call.arg(1));
        assertEquals("distortion", engineRig.path("slots").get(0).path("type").asText());
        assertEquals(D.amp().modelIndex("highgain"), engineRig.path("amp").path("model").asInt());
        assertEquals(out, call.arg(2));
        assertEquals(32, call.arg(3));

        Clip added = reamp.addTake(timeline, take.id, outcome, "High Gain: Lead");
        assertNotNull(added);
        assertEquals("Guitar take 1 (re-amp: High Gain: Lead)", added.name);
        assertEquals("audio/Guitar take 1 reamp High Gain Lead.wav", added.file);
        assertEquals(Clip.SOURCE_REAMP, added.source);
        assertEquals("High Gain: Lead", added.tone);
        assertEquals(take.takeGroup, added.takeGroup);
        assertEquals(2, added.takeNumber);
        assertFalse(added.muted);
        assertTrue(take.muted, "the original is kept as an inactive take for comparison");
        assertEquals(4.0, added.start);
        assertEquals(0.012, added.offset, "same timing as the DI and the original take");
        assertEquals(5.0, added.length);
        assertEquals(8.5, added.fileDuration);
        assertEquals(take.diFile, added.diFile);

        // re-amping the re-amp again: a third take, numbered file, tidy name
        Path second = reamp.targetFor(project, added, "High Gain: Lead");
        assertFalse(second.equals(out), "an existing file is never overwritten");
        Clip third = reamp.addTake(timeline, added.id, reamp.render(project, added, rig, second), "Clean");
        assertEquals(3, third.takeNumber);
        assertEquals("Guitar take 1 (re-amp: Clean)", third.name);
        assertEquals(3, timeline.takes(take.id).size());
        // switching back to the original for an A/B comparison
        assertTrue(timeline.setActiveTake(take.id));
        assertEquals(1, guitar.activeClips().size());
        timeline.undo();
        timeline.undo();
        timeline.undo();
        assertEquals(1, guitar.clips.size());
        assertNull(guitar.clips.get(0).takeGroup, "undo restores the clip as it was before the first re-amp");
    }

    @Test
    void explainsWhenThereIsNothingToReamp() throws IOException {
        RigModel rig = RigModel.defaultRig(D);
        Path out = project.audioDir().resolve("out.wav");
        Clip imported = timeline.addClip(guitar.id, "audio/Guitar take 01.wav", "imported", 0, 6.0);
        Outcome noDi = reamp.render(project, imported, rig, out);
        assertFalse(noDi.ok());
        assertTrue(noDi.error().contains("Record DI"), noDi.error());

        Files.delete(project.resolve(take.diFile));
        Outcome missing = reamp.render(project, take, rig, out);
        assertFalse(missing.ok());
        assertTrue(missing.error().contains("missing"), missing.error());
        assertFalse(reamp.render(project, imported, null, out).ok());
        assertTrue(stub.calls("reamp").isEmpty(), "the engine is not called for something that cannot work");
        assertNull(reamp.addTake(timeline, take.id, missing, "x"));
        assertEquals(2, guitar.clips.size());
    }

    @Test
    void engineFailureAndCancelAreReported() {
        RigModel rig = RigModel.defaultRig(D);
        Path out = reamp.targetFor(project, take, "");
        assertEquals("Guitar take 1 reamp.wav", out.getFileName().toString());
        stub.on("reamp", a -> new OfflineResult(false, "The rig could not be built", (Path) a[2], 0, 0, ""));
        Outcome failed = reamp.render(project, take, rig, out);
        assertFalse(failed.ok() || failed.cancelled());
        assertTrue(failed.error().contains("The rig could not be built"), failed.error());

        stub.on("reamp", a -> {
            reamp.cancel();
            return new OfflineResult(false, "Cancelled", (Path) a[2], 0, 0, "");
        });
        Outcome cancelled = reamp.render(project, take, rig, out);
        assertTrue(cancelled.cancelled());
        assertTrue(stub.names().contains("cancelOffline"));
        stub.on("offlineProgress", a -> 0.4f);
        assertEquals(0.4f, reamp.progress());
        assertNull(reamp.addTake(timeline, "no such clip", new Outcome(true, false, "", out, 8.5, ""), "x"));
    }

    // ------------------------------------------------------------------ waveforms
    @Test
    void waveformsComeFromTheEngineOnceAndAreCachedOnDisk(@TempDir Path cacheDir) throws Exception {
        Path file = project.resolve(take.file);
        AtomicInteger computed = new AtomicInteger();
        stub.on("probe", a -> new FileProbe(true, "", 48000, 2, 288000, 6.0));
        stub.on("computePeaks", a -> {
            computed.incrementAndGet();
            int buckets = (int) a[1];
            float[] peaks = new float[buckets * 2];
            for (int i = 0; i < buckets; i++) {  // silence in the first half, a rising ramp in the second
                float level = i < buckets / 2 ? 0f : (float) (i - buckets / 2) / (buckets / 2);
                peaks[i * 2] = -level;
                peaks[i * 2 + 1] = level * 0.5f;
            }
            return peaks;
        });
        ExecutorService io = Executors.newFixedThreadPool(2);
        try {
            WaveformCache cache = new WaveformCache(stub.engine, io, cacheDir);
            CountDownLatch loaded = new CountDownLatch(1);
            cache.addListener(loaded::countDown);
            assertNull(cache.get(file), "never computed on the calling thread: the first request only starts the work");
            assertNull(cache.get(file));
            assertTrue(loaded.await(5, TimeUnit.SECONDS));
            Waveform w = cache.get(file);
            assertNotNull(w);
            assertEquals(1, computed.get(), "two requests while loading, one computation");
            assertEquals(6.0, w.seconds());
            assertEquals(2400, w.buckets(), "400 buckets per second");

            float[] range = new float[2];
            assertTrue(w.range(0.5, 1.0, range));
            assertEquals(0f, range[0], 1e-6f);
            assertEquals(0f, range[1], 1e-6f);
            assertTrue(w.range(5.9, 6.0, range));
            assertTrue(range[0] < -0.9f && range[1] > 0.45f, range[0] + " .. " + range[1]);
            assertTrue(w.range(0.0, 6.0, range), "a whole-file query uses the reduced levels and still finds the extremes");
            assertEquals(-1f, range[0], 0.01f);
            assertEquals(0.5f, range[1], 0.01f);
            assertTrue(w.range(4.0, 4.0001, range), "narrower than one bucket still gives that bucket");
            assertFalse(w.range(7.0, 8.0, range));
            assertFalse(w.range(-2.0, 0.0, range));

            // a new session finds it on disk
            WaveformCache fresh = new WaveformCache(stub.engine, io, cacheDir);
            Waveform again = fresh.loadNow(file);
            assertEquals(1, computed.get(), "read from the disk cache");
            assertEquals(2400, again.buckets());
            // ...unless the file changed
            TestAudio.writeSineWav(file, 300, 0.5, 2.0, 48000, 2);
            fresh.invalidate(file);
            assertNotNull(fresh.loadNow(file));
            assertEquals(2, computed.get());

            // unreadable files are remembered, not retried on every repaint
            stub.on("probe", a -> new FileProbe(false, "not audio", 0, 0, 0, 0));
            Path bad = Files.writeString(cacheDir.resolve("notes.txt"), "hello");
            assertNull(fresh.loadNow(bad));
            assertNull(fresh.get(bad));
            assertNull(fresh.get(cacheDir.resolve("missing.wav")));
            assertNull(fresh.get(null));
            assertEquals(2, computed.get());
        } finally {
            io.shutdownNow();
        }
    }
}
