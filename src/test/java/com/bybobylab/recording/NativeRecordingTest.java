package com.bybobylab.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.bybobylab.audio.AudioTypes.FileProbe;
import com.bybobylab.audio.AudioTypes.SessionLoadResult;
import com.bybobylab.audio.NativeAudioEngine;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.export.ExportService;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectIndex;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.WaveformCache.Waveform;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.testutil.TestAudio;
import com.bybobylab.timeline.SessionBuilder;
import com.bybobylab.timeline.Timeline;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The recording services against the real native engine (no audio device is opened): a small generated
 * project is loaded, rendered, exported and re-amped for real. Skipped when bybobylab_audio.dll is not built.
 */
class NativeRecordingTest {
    private static NativeAudioEngine engine;
    private Database db;
    private SettingsService settings;
    private ProjectService projects;
    private Project project;
    private Timeline timeline;
    private Track rhythm, lead;

    @BeforeAll
    static void load() {
        assumeTrue(NativeLibrary.load(), "native library not built - run scripts\\build.ps1");
        engine = new NativeAudioEngine();
    }

    @AfterAll
    static void unload() {
        if (engine != null) engine.close();
    }

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        db = Database.inMemory();
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(ProjectIndex.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        settings.put(SettingKeys.PROJECTS_FOLDER, dir.resolve("projects").toString());
        projects = new ProjectService(db, settings, new EventBus(), engine);
        project = projects.createProject("Native");
        // a 3 s stereo "rhythm" file starting at 1 s and a 2 s mono "lead" at 3 s: the project is 5 s long
        rhythm = projects.addAudioTrack(project, TestAudio.writeSineWav(dir.resolve("src").resolve("rhythm.wav"), 220, 0.4, 3.0, 48000, 2), "Rhythm", 1.0);
        lead = projects.addAudioTrack(project, TestAudio.writeSineWav(dir.resolve("src").resolve("lead.wav"), 660, 0.3, 2.0, 44100, 1), "Lead", 3.0);
        timeline = new Timeline(project, engine.description().maxTracks());
    }

    @AfterEach
    void tearDown() { db.close(); }

    @Test
    void theEngineProbesImportedFilesAndLoadsTheSession() {
        assertEquals(3.0, rhythm.clips.get(0).fileDuration, 0.001, "durations come from the engine's probe");
        assertEquals(2.0, lead.clips.get(0).fileDuration, 0.001);
        SessionLoadResult loaded = engine.sessionLoad(SessionBuilder.json(project, engine.description()));
        assertTrue(loaded.ok(), loaded.error());
        assertEquals("", loaded.warnings());
        assertEquals(5.0, loaded.lengthSeconds(), 0.01);
        assertEquals(project.length(), loaded.lengthSeconds(), 0.01);

        // editing changes what the engine plays: trim the lead to half a second, and report a missing file
        timeline.trimEnd(lead.clips.get(0).id, 3.5);
        assertEquals(4.0, engine.sessionLoad(SessionBuilder.json(project, engine.description())).lengthSeconds(), 0.01);
        timeline.addClip(lead.id, "audio/not there.wav", "ghost", 0.0, 9.0);
        SessionLoadResult withMissing = engine.sessionLoad(SessionBuilder.json(project, engine.description()));
        assertTrue(withMissing.ok());
        assertFalse(withMissing.warnings().isEmpty(), "missing files are skipped and reported");
        engine.sessionLoad("{\"tracks\":[]}");
    }

    @Test
    void exportsARealMixdownToWavAndMp3() throws Exception {
        ExportService export = new ExportService(engine);
        String session = SessionBuilder.json(project, engine.description());
        Path wav = ExportService.uniqueTarget(project.exportsDir(), project.name, "wav");
        Path mp3 = ExportService.uniqueTarget(project.exportsDir(), project.name, "mp3");
        ExportService.Result whole = export.export(new ExportService.Request(session, wav, mp3, 16, 44100, 192, 0.0, 0.0));
        assertTrue(whole.ok(), whole.error());
        assertEquals(5.0, whole.seconds(), 0.01);
        FileProbe mix = engine.probe(wav);
        assertTrue(mix.ok(), mix.error());
        assertEquals(44100.0, mix.sampleRate());
        assertEquals(2, mix.channels());
        assertEquals(5.0, mix.seconds(), 0.01);
        assertTrue(Files.size(mp3) > 10_000 && Files.size(mp3) < Files.size(wav), "the MP3 is real and smaller than the WAV");
        assertEquals(5.0, engine.probe(mp3).seconds(), 0.2);
        // the mix is silent before the first clip and carries signal where the clips are
        float[] peaks = engine.computePeaks(wav, 50);  // 0.1 s per bucket
        assertEquals(0.0, peaks[5 * 2 + 1], 1e-4, "nothing plays during the first second");
        assertTrue(peaks[20 * 2 + 1] > 0.2, "the rhythm track at 2 s");
        assertTrue(peaks[35 * 2 + 1] > peaks[20 * 2 + 1], "rhythm and lead together at 3.5 s");

        // a range export, 24-bit at the device rate, MP3 only as well
        Path range = project.exportsDir().resolve("range.wav");
        ExportService.Result part = export.export(new ExportService.Request(session, range, null, 24, 48000, 192, 2.0, 3.5));
        assertTrue(part.ok(), part.error());
        assertEquals(1.5, engine.probe(range).seconds(), 0.01);
        Path only = project.exportsDir().resolve("only.mp3");
        ExportService.Result mp3Only = export.export(new ExportService.Request(session, null, only, 24, 0, 128, 0.0, 0.0));
        assertTrue(mp3Only.ok(), mp3Only.error());
        try (var files = Files.list(project.exportsDir())) {
            assertEquals(4, files.count(), "no temporary render is left in the exports folder");
        }

        // muting a track changes the mix; an empty project cannot be exported
        timeline.setTrackMute(rhythm.id, true);
        Path muted = project.exportsDir().resolve("muted.wav");
        assertTrue(export.export(new ExportService.Request(SessionBuilder.json(project, engine.description()), muted, null, 16, 44100, 192, 0.0, 0.0)).ok());
        assertEquals(0.0, engine.computePeaks(muted, 50)[20 * 2 + 1], 1e-4);
        ExportService.Result nothing = export.export(new ExportService.Request("{\"tracks\":[]}", project.exportsDir().resolve("empty.wav"), null, 16, 44100, 192, 0.0, 0.0));
        assertFalse(nothing.ok());
        assertFalse(Files.exists(project.exportsDir().resolve("empty.wav")));
    }

    @Test
    void reampsADiThroughARealRigAndPlaysItThroughATrackInsert() throws Exception {
        // the rhythm clip doubles as a take with a DI: a mono dry file of the same length
        Clip take = rhythm.clips.get(0);
        TestAudio.writeSineWav(project.audioDir().resolve("rhythm DI.wav"), 110, 0.25, 3.0, 48000, 1);
        take.diFile = "audio/rhythm DI.wav";
        RigModel rig = RigModel.defaultRig(engine.description());
        rig.pedals.add(RigModel.newPedal(engine.description(), "distortion"));
        rig.amp.model = "highgain";

        ReampService reamp = new ReampService(engine, settings);
        Path out = reamp.targetFor(project, take, "High Gain");
        ReampService.Outcome outcome = reamp.render(project, take, rig, out);
        assertTrue(outcome.ok(), outcome.error());
        assertEquals(5.5, outcome.seconds(), 0.01, "the DI plus 2.5 s of tail");
        FileProbe probe = engine.probe(out);
        assertEquals(2, probe.channels());
        assertEquals(5.5, probe.seconds(), 0.01);
        assertEquals(1.0f, reamp.progress());
        float[] peaks = engine.computePeaks(out, 11);
        assertTrue(peaks[2 * 2 + 1] > 0.05, "the amplifier produces sound from the DI");

        Clip added = reamp.addTake(timeline, take.id, outcome, "High Gain");
        assertNotNull(added);
        assertTrue(take.muted && !added.muted);
        SessionLoadResult loaded = engine.sessionLoad(SessionBuilder.json(project, engine.description()));
        assertTrue(loaded.ok() && loaded.warnings().isEmpty(), loaded.warnings());
        assertEquals(5.0, loaded.lengthSeconds(), 0.01, "the take keeps the clip's length; the tail is available by extending it");
        timeline.trimEnd(added.id, 99.0);
        assertEquals(1.0 + 5.5, added.end(), 0.01);

        // non-destructive alternative: the DI itself on a track with the rig as insert, rendered through the mixer
        Track di = timeline.placeDiOnNewTrack(take.id, rig);
        timeline.setTrackSolo(di.id, true);
        ExportService export = new ExportService(engine);
        Path wet = project.exportsDir().resolve("di through rig.wav");
        ExportService.Result r = export.export(new ExportService.Request(SessionBuilder.json(project, engine.description()), wet, null, 24, 48000, 192, 0.0, 0.0));
        assertTrue(r.ok(), r.error());
        assertTrue(r.seconds() > 6.5, "a track with an insert rig is rendered with its effect tail: " + r.seconds());
        assertTrue(engine.computePeaks(wet, 20)[4 * 2 + 1] > 0.05);
        timeline.setTrackRigEnabled(di.id, false);
        Path dry = project.exportsDir().resolve("di dry.wav");
        assertTrue(export.export(new ExportService.Request(SessionBuilder.json(project, engine.description()), dry, null, 24, 48000, 192, 0.0, 0.0)).ok());
        assertEquals(0.25, engine.computePeaks(dry, 20)[4 * 2 + 1], 0.03, "bypassed, the DI plays as recorded");
        engine.sessionLoad("{\"tracks\":[]}");
    }

    @Test
    void waveformsAreComputedByTheEngineAndCached(@TempDir Path cacheDir) throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        try {
            Path file = project.resolve(rhythm.clips.get(0).file);
            WaveformCache cache = new WaveformCache(engine, io, cacheDir);
            Waveform w = cache.loadNow(file);
            assertNotNull(w);
            assertEquals(3.0, w.seconds(), 0.001);
            float[] range = new float[2];
            assertTrue(w.range(1.0, 1.05, range));
            assertEquals(-0.4f, range[0], 0.02f, "the sine's troughs");
            assertEquals(0.4f, range[1], 0.02f, "and its crests");
            try (var files = Files.list(cacheDir)) {
                assertEquals(1, files.filter(f -> f.getFileName().toString().endsWith(".peaks")).count());
            }
            assertEquals(w.buckets(), new WaveformCache(engine, io, cacheDir).loadNow(file).buckets());
            assertEquals(null, cache.loadNow(Files.writeString(cacheDir.resolve("text.wav"), "not audio")));
        } finally {
            io.shutdownNow();
        }
    }
}
