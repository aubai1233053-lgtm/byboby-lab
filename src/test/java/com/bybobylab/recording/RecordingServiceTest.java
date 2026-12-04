package com.bybobylab.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.database.Database;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.RecordingService.Plan;
import com.bybobylab.recording.RecordingService.PunchRange;
import com.bybobylab.recording.RecordingService.RecordingException;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.Timeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the engine is asked to record, and where the result is placed on the timeline. */
class RecordingServiceTest {
    private Database db;
    private SettingsService settings;
    private RecordingService recorder;
    private AudioStatus status = EngineStub.running(2);
    private Project project;
    private Timeline timeline;
    private Track guitar;

    @BeforeEach
    void setUp(@TempDir Path dir) {
        db = Database.inMemory();
        db.migrate(SettingsService.MIGRATIONS);
        settings = new SettingsService(db, null);
        recorder = new RecordingService(new NullAudioEngine(), settings, () -> status);
        project = new Project();
        project.setFolder(dir.resolve("Song"));
        timeline = new Timeline(project);
        guitar = timeline.addTrack("Guitar");
        timeline.addTrack("Vocals");
        timeline.setArmed(guitar.id, true);
    }

    @AfterEach
    void tearDown() { db.close(); }

    private static RecordResult result(Plan plan, double seconds, double start, double latency, List<Double> wraps) {
        return new RecordResult(true, "", plan.request().diPath(), plan.request().processedPath(), Math.round(seconds * 48000), 48000.0, seconds, start, latency, true, wraps, 0);
    }

    // ------------------------------------------------------------------ what is impossible
    @Test
    void explainsWhyRecordingIsImpossible() {
        String noProject = assertThrows(RecordingException.class, () -> recorder.plan(null, null)).getMessage();
        assertTrue(noProject.contains("project"), noProject);
        assertThrows(RecordingException.class, () -> recorder.plan(new Project(), null), "a project that was never stored has nowhere to put audio");

        timeline.setArmed(guitar.id, false);
        String noTrack = assertThrows(RecordingException.class, () -> recorder.plan(project, null)).getMessage();
        assertTrue(noTrack.contains("armed"), noTrack);
        timeline.setArmed(guitar.id, true);

        status = AudioStatus.stopped();
        String noDevice = assertThrows(RecordingException.class, () -> recorder.plan(project, null)).getMessage();
        assertTrue(noDevice.contains("No audio device"), noDevice);
        status = null;
        assertThrows(RecordingException.class, () -> recorder.plan(project, null));

        status = EngineStub.running(0);
        String noInput = assertThrows(RecordingException.class, () -> recorder.plan(project, null)).getMessage();
        assertTrue(noInput.contains("input"), noInput);

        status = EngineStub.running(1);
        assertNotNull(recorder.plan(project, null));
        timeline.setStereoInput(guitar.id, true);
        String mono = assertThrows(RecordingException.class, () -> recorder.plan(project, null)).getMessage();
        assertTrue(mono.contains("only one input"), mono);
        timeline.setStereoInput(guitar.id, false);

        String punch = assertThrows(RecordingException.class, () -> recorder.plan(project, new PunchRange(4.0, 4.0))).getMessage();
        assertTrue(punch.contains("punch"), punch);
        assertThrows(RecordingException.class, () -> recorder.plan(project, new PunchRange(6.0, 2.0)));
        assertThrows(RecordingException.class, () -> recorder.plan(project, new PunchRange(-1.0, 2.0)));
    }

    // ------------------------------------------------------------------ the request
    @Test
    void buildsTheRequestFromProjectAndSettings() {
        project.beatsPerBar = 3;
        project.tempo = 90;
        recorder.setToneNameSupplier(() -> "Plexi Crunch");
        Plan plan = recorder.plan(project, null);
        RecordRequest q = plan.request();
        Path audio = project.folder().resolve("audio");
        assertEquals(audio.resolve("Guitar take 01.wav"), q.processedPath());
        assertEquals(audio.resolve("Guitar take 01 DI.wav"), q.diPath(), "the DI is recorded by default");
        assertEquals(q.processedPath(), plan.audioPath());
        assertEquals(q.diPath(), plan.diPath());
        assertFalse(q.diStereo());
        assertEquals(24, q.bitDepth());
        assertTrue(q.withTransport(), "the session plays along while recording");
        assertEquals(3, q.countInBeats(), "one bar of count-in in 3/4");
        assertEquals(-1.0, q.punchIn());
        assertEquals(-1.0, q.punchOut());
        assertEquals(guitar.id, plan.trackId());
        assertEquals(1, plan.takeNumber());
        assertFalse(plan.loopActive());
        assertFalse(plan.punch());
        assertEquals("Plexi Crunch", plan.tone());
        assertEquals(2.0, RecordingService.countInSeconds(plan), 1e-9, "three beats at 90 bpm");
        assertTrue(Files.isDirectory(audio), "the audio folder exists before the engine opens the files");

        settings.put(SettingKeys.RECORDING_RECORD_DI, false);
        settings.put(SettingKeys.RECORDING_BIT_DEPTH, 16);
        settings.put(SettingKeys.RECORDING_COUNT_IN_BARS, 2);
        project.beatsPerBar = 4;
        timeline.setLoop(8.0, 12.0);
        timeline.setLoopEnabled(true);
        Plan second = recorder.plan(project, new PunchRange(8.5, 11.0));
        assertNull(second.request().diPath(), "DI off: only the processed signal");
        assertNull(second.diPath());
        assertEquals(16, second.request().bitDepth());
        assertEquals(8, second.request().countInBeats());
        assertEquals(8.5, second.request().punchIn());
        assertEquals(11.0, second.request().punchOut());
        assertTrue(second.punch());
        assertTrue(second.loopActive());
        assertEquals(8.0, second.loopStart());
        assertEquals(12.0, second.loopEnd());

        settings.put(SettingKeys.RECORDING_BIT_DEPTH, 20);
        settings.put(SettingKeys.RECORDING_COUNT_IN_BARS, 0);
        Plan third = recorder.plan(project, null);
        assertEquals(24, third.request().bitDepth(), "an unsupported depth falls back to 24 bit");
        assertEquals(0, third.request().countInBeats());
        settings.put(SettingKeys.RECORDING_BIT_DEPTH, 32);
        assertEquals(32, recorder.plan(project, null).request().bitDepth());
    }

    @Test
    void stereoInputRecordsInputsOneAndTwoWithoutTheRig() {
        timeline.setStereoInput(guitar.id, true);
        recorder.setToneNameSupplier(() -> "Plexi Crunch");
        Plan plan = recorder.plan(project, null);
        assertTrue(plan.stereo());
        assertTrue(plan.request().diStereo());
        assertNull(plan.request().processedPath());
        assertEquals(project.audioDir().resolve("Guitar take 01.wav"), plan.request().diPath());
        assertEquals(plan.request().diPath(), plan.audioPath());
        assertNull(plan.diPath(), "the stereo file is the take itself, not a DI for re-amping");
        assertEquals("", plan.tone());

        List<Clip> clips = recorder.takes(project, plan, result(plan, 5.0, 0.0, 0.0, List.of()));
        assertEquals("audio/Guitar take 01.wav", clips.get(0).file);
        assertFalse(clips.get(0).hasDi());
    }

    @Test
    void takeFilesGetUniqueReadableNames() throws IOException {
        timeline.renameTrack(guitar.id, "Lead: Gtr/1?");
        Plan first = recorder.plan(project, null);
        assertEquals("Lead Gtr 1 take 01.wav", first.audioPath().getFileName().toString());
        assertEquals("Lead Gtr 1 take 01 DI.wav", first.diPath().getFileName().toString());
        Files.writeString(first.audioPath(), "recorded");
        assertEquals(2, recorder.plan(project, null).takeNumber());
        Files.writeString(project.audioDir().resolve("lead gtr 1 TAKE 07 di.wav"), "an orphaned DI still reserves its number");
        Plan next = recorder.plan(project, null);
        assertEquals(8, next.takeNumber());
        assertEquals("Lead Gtr 1 take 08.wav", next.audioPath().getFileName().toString());
        assertFalse(Files.exists(next.audioPath()));
        // other tracks count on their own
        timeline.setArmed(project.tracks.get(1).id, true);
        assertEquals("Vocals take 01.wav", recorder.plan(project, null).audioPath().getFileName().toString());
    }

    // ------------------------------------------------------------------ placement
    @Test
    void placesATakeWithLatencyCompensation() {
        Plan plan = recorder.plan(project, null);
        RecordResult r = result(plan, 10.0, 4.0, 0.020, List.of());
        assertEquals(0.020, recorder.latencySeconds(r), 1e-12, "the engine's figure when nothing was measured");
        List<Clip> clips = recorder.takes(project, plan, r);
        assertEquals(1, clips.size());
        Clip c = clips.get(0);
        assertEquals(4.0, c.start, "where the first sample was captured");
        assertEquals(0.020, c.offset, 1e-12, "shifted earlier by the round trip");
        assertEquals(9.980, c.length, 1e-12);
        assertEquals(10.0, c.fileDuration);
        assertEquals("audio/Guitar take 01.wav", c.file, "stored relative to the project");
        assertEquals("audio/Guitar take 01 DI.wav", c.diFile);
        assertEquals("Guitar take 1", c.name);
        assertEquals(Clip.SOURCE_RECORDING, c.source);
        assertNull(c.takeGroup);
        assertFalse(c.muted);

        // a loopback measurement replaces the driver's figure; the manual offset is added on top
        settings.put(SettingKeys.AUDIO_MEASURED_LATENCY_MS, 12.5);
        assertEquals(0.0125, recorder.latencySeconds(r), 1e-12);
        settings.put(SettingKeys.RECORDING_LATENCY_OFFSET_MS, 3.0);
        assertEquals(0.0155, recorder.takes(project, plan, r).get(0).offset, 1e-12);
        settings.put(SettingKeys.AUDIO_MEASURED_LATENCY_MS, -1.0);
        assertEquals(0.023, recorder.latencySeconds(r), 1e-12, "-1 means never measured");

        // an offset that makes the compensation negative moves the clip later instead of reading before the file
        settings.put(SettingKeys.RECORDING_LATENCY_OFFSET_MS, -50.0);
        Clip late = recorder.takes(project, plan, r).get(0);
        assertEquals(0.0, late.offset);
        assertEquals(4.030, late.start, 1e-12);
        assertEquals(10.0, late.length, 1e-12);

        assertTrue(recorder.takes(project, plan, result(plan, 0.0, 0.0, 0.01, List.of())).isEmpty(), "nothing captured, nothing placed");
        assertTrue(recorder.takes(project, plan, result(plan, 0.02, 0.0, 0.0, List.of())).isEmpty(), "too short to be a take");
    }

    @Test
    void everyLoopPassBecomesATakeWithTheNewestActive() {
        timeline.setLoop(8.0, 12.0);
        timeline.setLoopEnabled(true);
        Plan plan = recorder.plan(project, null);
        // started at 8.0, the transport wrapped after 4 s and 8 s, stopped 2.5 s into the third pass
        List<Clip> clips = recorder.takes(project, plan, result(plan, 10.5, 8.0, 0.010, List.of(4.0, 8.0)));
        assertEquals(3, clips.size());
        String group = clips.get(0).takeGroup;
        assertNotNull(group);
        for (int i = 0; i < 3; i++) {
            Clip c = clips.get(i);
            assertEquals(group, c.takeGroup, "one take group");
            assertEquals(i + 1, c.takeNumber);
            assertEquals(8.0, c.start, "every pass starts at the loop start");
            assertEquals(i * 4.0 + 0.010, c.offset, 1e-12, "pass k begins at wraps[k-1] in the file, plus the latency");
            assertEquals("audio/Guitar take 01.wav", c.file, "all passes are clips on the same file");
            assertEquals("audio/Guitar take 01 DI.wav", c.diFile);
            assertEquals("Guitar take 1." + (i + 1), c.name);
        }
        assertEquals(4.0, clips.get(0).length, 1e-12);
        assertEquals(4.0, clips.get(1).length, 1e-12);
        assertEquals(2.49, clips.get(2).length, 1e-12);
        assertEquals(List.of(true, true, false), clips.stream().map(c -> c.muted).toList(), "the newest take is active, the others are kept inactive");

        // a few stray notes after the last wrap do not replace the last complete take
        List<Clip> shortTail = recorder.takes(project, plan, result(plan, 8.6, 8.0, 0.010, List.of(4.0, 8.0)));
        assertEquals(3, shortTail.size());
        assertEquals(List.of(true, false, true), shortTail.stream().map(c -> c.muted).toList());

        // recording started before the loop: the first pass begins where the transport was
        List<Clip> early = recorder.takes(project, plan, result(plan, 9.0, 6.0, 0.0, List.of(6.0)));
        assertEquals(2, early.size());
        assertEquals(6.0, early.get(0).start);
        assertEquals(6.0, early.get(0).length, 1e-12);
        assertEquals(8.0, early.get(1).start);
        assertEquals(6.0, early.get(1).offset, 1e-12);
        assertEquals(3.0, early.get(1).length, 1e-12);

        // nonsense wrap positions are ignored rather than producing broken clips
        assertEquals(1, recorder.takes(project, plan, result(plan, 3.0, 8.0, 0.0, List.of(0.0, 5.0, -1.0))).size());
    }

    @Test
    void punchRecordingPlacesOnlyTheCapturedRange() {
        Plan plan = recorder.plan(project, new PunchRange(5.0, 7.0));
        // the engine captured exactly the punch range and reports its start
        Clip c = recorder.takes(project, plan, result(plan, 2.0, 5.0, 0.015, List.of())).get(0);
        assertEquals(5.0, c.start);
        assertEquals(0.015, c.offset, 1e-12);
        assertEquals(1.985, c.length, 1e-12);
        assertTrue(c.end() <= 7.0 + 1e-9, "nothing outside the punch range");
    }

    @Test
    void placeAddsTheTakesToTheArmedTrackAsOneUndoStep() throws IOException {
        timeline.setLoop(0.0, 4.0);
        timeline.setLoopEnabled(true);
        Plan plan = recorder.plan(project, null);
        int depth = timeline.undoDepth();
        List<Clip> added = recorder.place(timeline, plan, result(plan, 9.0, 0.0, 0.005, List.of(4.0, 8.0)));
        assertEquals(3, added.size());
        assertEquals(3, guitar.clips.size());
        assertEquals(1, guitar.activeClips().size());
        assertEquals(2, guitar.activeClips().get(0).takeNumber, "one second into the third pass is not yet a take worth switching to");
        assertEquals(depth + 1, timeline.undoDepth());
        assertTrue(project.dirty());
        timeline.undo();
        assertTrue(guitar.clips.isEmpty());

        // the track was deleted while recording: the take still lands on a track
        Plan orphan = recorder.plan(project, null);
        timeline.deleteTrack(guitar.id);
        depth = timeline.undoDepth();
        List<Clip> rescued = recorder.place(timeline, orphan, result(orphan, 3.0, 1.0, 0.0, List.of()));
        assertEquals(1, rescued.size());
        Track replacement = project.trackOfClip(rescued.get(0).id).orElseThrow();
        assertEquals("Guitar", replacement.name);
        assertEquals(depth + 1, timeline.undoDepth());
    }

    @Test
    void aFailedRecordingNeverDeletesWhatWasCaptured() throws IOException {
        Plan plan = recorder.plan(project, null);
        Files.write(plan.audioPath(), new byte[50_000]);
        RecordResult failed = new RecordResult(false, "The disk is full", null, null, 0, 0, 0, 0, 0, false, List.of(), 0);
        String message = assertThrows(RecordingException.class, () -> recorder.place(timeline, plan, failed)).getMessage();
        assertTrue(message.contains("The disk is full"), message);
        assertTrue(message.contains(plan.audioPath().getParent().toString()), "the user is told where the audio is: " + message);
        assertTrue(Files.exists(plan.audioPath()));
        assertThrows(RecordingException.class, () -> recorder.place(timeline, plan, null));
        assertTrue(guitar.clips.isEmpty());

        // an empty recording leaves no empty files behind, but real audio is never removed
        Plan empty = recorder.plan(project, null);
        Files.write(empty.audioPath(), new byte[44]);
        Files.write(empty.diPath(), new byte[44]);
        assertTrue(recorder.place(timeline, empty, result(empty, 0.0, 0.0, 0.0, List.of())).isEmpty());
        assertFalse(Files.exists(empty.audioPath()));
        assertFalse(Files.exists(empty.diPath()));
        assertTrue(Files.exists(plan.audioPath()));
    }
}
