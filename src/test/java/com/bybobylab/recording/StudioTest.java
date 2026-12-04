package com.bybobylab.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.DeviceConfig;
import com.bybobylab.audio.AudioTypes.OpenResult;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.AudioTypes.RecordStartResult;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.mixer.MixerService;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectIndex;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.ProjectStore;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.RecordingService.Plan;
import com.bybobylab.recording.RecordingService.RecordingException;
import com.bybobylab.recording.Studio.RecordState;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.testutil.TestAudio;
import com.bybobylab.timeline.Timeline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The studio: keeping the engine in step with the project, transport, the recording sequence, saving. */
class StudioTest {
    private EngineStub stub;
    private Database db;
    private SettingsService settings;
    private AppExecutors executors;
    private EventBus events;
    private AudioDeviceService devices;
    private ProjectService projects;
    private Studio studio;
    private Path temp;
    private Project project;
    private Timeline timeline;
    private Track guitar;

    @BeforeEach
    void setUp(@TempDir Path dir) throws IOException {
        temp = dir;
        stub = new EngineStub();
        stub.on("isAvailable", a -> true).on("openDevice", a -> new OpenResult(true, "")).on("status", a -> EngineStub.running(2));
        db = Database.inMemory();
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(ProjectIndex.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        settings.put(SettingKeys.PROJECTS_FOLDER, dir.resolve("projects").toString());
        executors = new AppExecutors();
        events = new EventBus();
        devices = new AudioDeviceService(stub.engine, settings, events, executors);
        projects = new ProjectService(db, settings, events, stub.engine);
        studio = new Studio(stub.engine, devices, settings, events, executors, projects, new MixerService(stub.engine, devices));
        studio.setCoalesceMillis(0);

        Project created = projects.createProject("Session");
        projects.addAudioTrack(created, TestAudio.writeSineWav(dir.resolve("src").resolve("riff.wav"), 196, 0.3, 4.0, 48000, 1), "Guitar", 2.0);
        projects.save(created);
        project = projects.open(created.folder());
        timeline = studio.timeline();
        guitar = project.tracks.get(0);
        settle();
    }

    @AfterEach
    void tearDown() {
        studio.close();
        executors.close();
        db.close();
    }

    /** Waits until everything queued on the worker threads so far has run. */
    private void settle() {
        executors.onAudioControl(() -> null).join();
        executors.onIo(() -> null).join();
        executors.onAudioControl(() -> null).join();
    }

    private void openDevice() {
        assertTrue(devices.apply(new DeviceConfig("wasapi", "in", "out", false, 0, 0)).join().ok());
        settle();
    }

    private static void await(BooleanSupplier condition, String what) {
        long deadline = System.currentTimeMillis() + 3000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for " + what);
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static <T> T get(CompletableFuture<T> future) throws Exception { return future.get(5, TimeUnit.SECONDS); }

    private static String failure(CompletableFuture<?> future) throws Exception {
        try {
            future.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            assertTrue(e.getCause() instanceof RecordingException, String.valueOf(e.getCause()));
            return e.getCause().getMessage();
        }
        return fail("The operation should have failed");
    }

    // ------------------------------------------------------------------ session synchronisation
    @Test
    void openingAProjectLoadsItsSessionTempoAndLoop() {
        assertNotNull(timeline);
        assertSame(project, timeline.project());
        JsonNode session = Json.parse((String) stub.last("sessionLoad").arg(0));
        String file = session.path("tracks").get(0).path("clips").get(0).path("file").asText();
        assertEquals(project.audioDir().resolve("riff.wav"), Path.of(file));
        assertEquals(2.0, session.path("tracks").get(0).path("clips").get(0).path("start").asDouble());
        assertEquals((float) project.tempo, stub.last("setTempo").arg(0));
        assertEquals(false, stub.last("sessionSetLoop").arg(0));

        List<Object> replaced = new ArrayList<>();
        events.subscribe(Studio.TimelineReplaced.class, replaced::add);
        projects.closeCurrent();
        settle();
        assertNull(studio.timeline());
        assertTrue(studio.project().isEmpty());
        assertEquals("{\"tracks\":[]}", stub.last("sessionLoad").arg(0), "closing the project empties the engine's session");
        assertEquals(1, replaced.size());
    }

    @Test
    void structuralEditsAreCoalescedAndMixerMovesGoStraightToTheEngine() throws Exception {
        Clip clip = guitar.clips.get(0);
        studio.setCoalesceMillis(80);
        stub.clear();
        for (int i = 1; i <= 30; i++) timeline.moveClip(clip.id, 2.0 + i * 0.1, null);  // a drag
        timeline.split(clip.id, 6.0);
        assertTrue(stub.calls("sessionLoad").isEmpty(), "nothing is sent while the edits are still coming");
        await(() -> !stub.calls("sessionLoad").isEmpty(), "the coalesced session load");
        Thread.sleep(250);
        settle();
        assertEquals(1, stub.calls("sessionLoad").size(), "31 edits, one session load");
        assertEquals(2, Json.parse((String) stub.last("sessionLoad").arg(0)).path("tracks").get(0).path("clips").size(), "and it carries the final state");

        // fader, pan, mute and solo: immediately, without rebuilding the session
        stub.clear();
        timeline.setTrackGainDb(guitar.id, -6.0);
        EngineStub.Call mix = stub.last("sessionSetTrackMix");
        assertEquals(0, mix.arg(0));
        assertEquals(0.5012f, (float) mix.arg(1), 1e-4f);
        timeline.setTrackPan(guitar.id, 0.25);
        timeline.setTrackMute(guitar.id, true);
        timeline.setTrackSolo(guitar.id, true);
        assertEquals(4, stub.calls("sessionSetTrackMix").size());
        mix = stub.last("sessionSetTrackMix");
        assertEquals(0.25f, mix.arg(2));
        assertEquals(true, mix.arg(3));
        assertEquals(true, mix.arg(4));
        Thread.sleep(200);
        settle();
        assertTrue(stub.calls("sessionLoad").isEmpty(), "mixer moves never reload the session");

        // loop and tempo are parameters too
        timeline.setLoop(1.0, 3.0);
        timeline.setLoopEnabled(true);
        assertEquals(List.of(true, 1.0, 3.0), List.of(stub.last("sessionSetLoop").args()));
        timeline.setTempo(100.0);
        assertEquals(100f, stub.last("setTempo").arg(0));

        // undo restores an earlier state: session, loop and tempo are all sent again
        stub.clear();
        timeline.undo();
        await(() -> !stub.calls("sessionLoad").isEmpty() || !stub.calls("setTempo").isEmpty(), "the state after undo");
        assertEquals(120f, stub.last("setTempo").arg(0));
        studio.setCoalesceMillis(0);
        get(studio.sendSessionNow());  // flush what the undo left pending
        Thread.sleep(250);
        settle();
        stub.clear();
        get(studio.sendSessionNow());
        assertTrue(stub.calls("sessionLoad").isEmpty(), "an unchanged session is not loaded again");
    }

    @Test
    void everythingIsSentAgainWhenTheDeviceStartsAndWhenTheSessionIsClaimed() throws Exception {
        timeline.setLoop(4.0, 8.0);
        timeline.setLoopEnabled(true);
        settle();
        stub.clear();
        openDevice();  // publishes EngineStarted
        assertEquals(1, stub.calls("sessionLoad").size(), "the engine forgot the session when it restarted");
        assertEquals((float) project.tempo, stub.last("setTempo").arg(0));
        assertEquals(List.of(true, 4.0, 8.0), List.of(stub.last("sessionSetLoop").args()));
        assertEquals(false, stub.last("setMetronome").arg(0));

        // another workspace borrows the engine's session player: the studio sends nothing meanwhile...
        studio.setSessionOwner(false);
        stub.clear();
        timeline.addTrack("Bass");
        timeline.setTempo(90);
        timeline.setLoopEnabled(false);
        events.publish(new AudioDeviceService.EngineStarted(EngineStub.running(2)));
        settle();
        assertTrue(stub.calls("sessionLoad").isEmpty());
        assertTrue(stub.calls("setTempo").isEmpty());
        assertTrue(stub.calls("sessionSetLoop").isEmpty());
        // ...and claims it back with the current project, whether or not it changed
        studio.setSessionOwner(true);
        settle();
        assertEquals(1, stub.calls("sessionLoad").size());
        assertEquals(2, Json.parse((String) stub.last("sessionLoad").arg(0)).path("tracks").size());
        assertEquals(90f, stub.last("setTempo").arg(0));
        assertEquals(false, stub.last("sessionSetLoop").arg(0));
        stub.clear();
        studio.setSessionOwner(true);
        get(studio.resendSession());
        assertEquals(2, stub.calls("sessionLoad").size(), "showing the workspace again always reloads the session");
    }

    @Test
    void tracksAddedByAnotherModuleReachTheTimelineAndTheEngine() throws Exception {
        List<Timeline.Event> seen = new ArrayList<>();
        timeline.addListener(seen::add);
        timeline.renameTrack(guitar.id, "Rhythm");
        assertTrue(timeline.canUndo());
        projects.addAudioTrack(project, TestAudio.writeTone(temp.resolve("src").resolve("backing.wav")), "Backing");
        settle();
        assertEquals(Timeline.Change.RESTORED, seen.get(seen.size() - 1).change());
        assertFalse(timeline.canUndo(), "history from before the outside change no longer applies");
        assertEquals(2, Json.parse((String) stub.last("sessionLoad").arg(0)).path("tracks").size());
    }

    @Test
    void sessionWarningsArePublishedOnce() throws Exception {
        List<String> warnings = new ArrayList<>();
        events.subscribe(Studio.SessionWarning.class, w -> warnings.add(w.message()));
        stub.on("sessionLoad", a -> new com.bybobylab.audio.AudioTypes.SessionLoadResult(true, "", "Cannot load missing.wav", 6.0));
        timeline.addTrack("A");
        settle();
        timeline.addTrack("B");
        settle();
        assertEquals(List.of("Cannot load missing.wav"), warnings);
    }

    // ------------------------------------------------------------------ transport
    @Test
    void transportDrivesTheSession() {
        stub.clear();
        studio.seek(3.0);
        studio.play();
        assertTrue(studio.state().playing());
        assertEquals(List.of("sessionSeek", "sessionPlay"), stub.names());
        stub.delegate.simulateSessionAdvance(2.5);
        assertEquals(5.5, studio.position(), 1e-9);
        studio.pause();
        assertFalse(studio.state().playing());
        assertEquals(5.5, studio.position(), 1e-9, "pause keeps the position");
        studio.play();
        stub.delegate.simulateSessionAdvance(1.0);
        studio.stop();
        assertEquals(5.5, studio.position(), 1e-9, "stop returns to where playback started");
        studio.stop();
        assertEquals(0.0, studio.position(), "stop again goes to the beginning");
        studio.seek(-4.0);
        assertEquals(0.0, studio.position());

        // previous / next step through clip edges (the clip lies at 2..6) and loop boundaries
        studio.nextEdge();
        assertEquals(2.0, studio.position());
        studio.nextEdge();
        assertEquals(6.0, studio.position());
        studio.nextEdge();
        assertEquals(6.0, studio.position(), "after the last edge: the end");
        timeline.setLoop(3.0, 4.0);
        studio.previousEdge();
        assertEquals(4.0, studio.position());
        studio.previousEdge();
        studio.previousEdge();
        assertEquals(2.0, studio.position());
        studio.previousEdge();
        assertEquals(0.0, studio.position());
        studio.goToEnd();
        assertEquals(6.0, studio.position());
        studio.goToStart();
        assertEquals(0.0, studio.position());
    }

    // ------------------------------------------------------------------ recording
    @Test
    void recordsATakeOntoTheArmedTrack() throws Exception {
        openDevice();
        stub.delegate.setSimulateRecording(true);
        List<Object> published = new ArrayList<>();
        events.subscribe(Studio.Recorded.class, published::add);
        events.subscribe(Studio.RecordStateChanged.class, e -> published.add(e.state()));
        timeline.setArmed(guitar.id, true);
        assertTrue(project.dirty());
        studio.seek(1.0);
        stub.clear();

        Plan plan = get(studio.startRecording());
        assertEquals(RecordState.RECORDING, studio.recordState());
        assertSame(plan, studio.activePlan());
        RecordRequest request = (RecordRequest) stub.last("recordStart").arg(0);
        assertEquals(plan.request(), request);
        assertEquals(project.audioDir().resolve("Guitar take 01.wav"), request.processedPath());
        assertEquals(project.audioDir().resolve("Guitar take 01 DI.wav"), request.diPath());
        assertEquals(4, request.countInBeats());
        List<String> order = stub.names();
        assertTrue(order.indexOf("setTempo") >= 0 && order.indexOf("setTempo") < order.indexOf("recordStart"), order.toString());
        assertTrue(order.indexOf("setMetronome") < order.indexOf("recordStart"));
        assertEquals(false, stub.last("setMetronome").arg(0), "the metronome is off unless the user wants it");
        Path autosave = project.folder().resolve(ProjectStore.AUTOSAVE_FILE);
        await(() -> Files.isRegularFile(autosave), "the autosave before the take");
        assertEquals("A recording is already in progress.", failure(studio.startRecording()));
        studio.play();
        studio.seek(9.0);
        assertEquals(1.0, studio.position(), "the transport belongs to the recording while it runs");

        stub.delegate.setNextRecordResult(new RecordResult(true, "", request.diPath(), request.processedPath(), 288000, 48000.0, 6.0, 1.0, 0.012, true, List.of(), 0));
        Files.delete(autosave);
        List<Clip> clips = get(studio.stopRecording());
        assertEquals(RecordState.IDLE, studio.recordState());
        assertNull(studio.activePlan());
        assertEquals(1, clips.size());
        Clip take = clips.get(0);
        assertSame(take, guitar.clips.get(1));
        assertEquals(1.0, take.start);
        assertEquals(0.012, take.offset, 1e-12);
        assertEquals(5.988, take.length, 1e-12);
        assertEquals("audio/Guitar take 01.wav", take.file);
        assertEquals("audio/Guitar take 01 DI.wav", take.diFile);
        assertTrue(Files.isRegularFile(project.resolve(take.file)));
        assertTrue(Files.isRegularFile(project.resolve(take.diFile)));
        order = stub.names();
        assertTrue(order.indexOf("recordStop") < order.lastIndexOf("setMetronome"));
        await(() -> Files.isRegularFile(autosave), "the autosave after the take");
        settle();
        assertEquals(2, ProjectStore.loadAutosave(project.folder()).tracks.get(0).clips.size(), "and autosaved again with the take on it");
        assertEquals(2, Json.parse((String) stub.last("sessionLoad").arg(0)).path("tracks").get(0).path("clips").size(), "the take plays back at once");
        assertEquals(List.of(RecordState.STARTING, RecordState.RECORDING, RecordState.STOPPING, RecordState.IDLE), published.subList(0, 4));
        assertTrue(published.get(4) instanceof Studio.Recorded);
        assertTrue(get(studio.stopRecording()).isEmpty(), "stopping when nothing records does nothing");
        timeline.undo();
        assertEquals(1, guitar.clips.size(), "a take can be undone (the file stays on disk)");
        assertTrue(Files.isRegularFile(project.resolve(take.file)));
    }

    @Test
    void metronomePunchAndLoopAreSetUpBeforeRecording() throws Exception {
        openDevice();
        stub.delegate.setSimulateRecording(true);
        settings.put(SettingKeys.RECORDING_METRONOME, true);
        settings.put(SettingKeys.RECORDING_METRONOME_DB, -12.0);
        settings.put(SettingKeys.RECORDING_COUNT_IN_BARS, 0);
        timeline.setArmed(guitar.id, true);
        studio.setPunchEnabled(true);
        String noRange = failure(studio.startRecording());
        assertTrue(noRange.contains("time selection"), noRange);
        assertEquals(RecordState.IDLE, studio.recordState());

        timeline.setTimeRange(5.0, 7.0);
        timeline.setLoop(4.0, 8.0);
        timeline.setLoopEnabled(true);
        studio.seek(6.0);  // the playhead is inside the punch range
        stub.clear();
        Plan plan = get(studio.startRecording());
        assertEquals(5.0, plan.request().punchIn());
        assertEquals(7.0, plan.request().punchOut());
        assertEquals(0, plan.request().countInBeats());
        assertEquals(3.0, stub.last("sessionSeek").arg(0), "one bar of pre-roll before the punch-in point");
        assertEquals(List.of(true, 4, -12f), List.of(stub.last("setMetronome").args()));
        assertEquals(List.of(true, 4.0, 8.0), List.of(stub.last("sessionSetLoop").args()));
        List<String> order = stub.names();
        assertTrue(order.indexOf("sessionSeek") < order.indexOf("recordStart"));

        stub.clear();
        studio.pause();  // pause and stop both end the take
        await(() -> studio.recordState() == RecordState.IDLE && guitar.clips.size() == 2, "the take to be placed");
        assertEquals(false, stub.last("setMetronome").arg(0), "the click stops with the take");

        // with the playhead well before the punch-in point there is no seek
        studio.seek(1.0);
        stub.clear();
        get(studio.startRecording());
        assertTrue(stub.calls("sessionSeek").isEmpty());
        studio.stop();
        await(() -> studio.recordState() == RecordState.IDLE && guitar.clips.size() == 3, "the second take to be placed");
    }

    @Test
    void refusalsAndFailuresAreReportedAndLeaveTheStudioUsable() throws Exception {
        // no device yet
        timeline.setArmed(guitar.id, true);
        stub.clear();
        String noDevice = failure(studio.startRecording());
        assertTrue(noDevice.contains("No audio device"), noDevice);
        assertTrue(stub.calls("recordStart").isEmpty(), "the engine is not even asked");
        assertEquals(RecordState.IDLE, studio.recordState());

        openDevice();
        timeline.setArmed(guitar.id, false);
        assertTrue(failure(studio.startRecording()).contains("armed"));
        timeline.setArmed(guitar.id, true);

        // the engine refuses
        stub.on("recordStart", a -> new RecordStartResult(false, "The interface is busy", false, 0));
        settings.put(SettingKeys.RECORDING_METRONOME, true);
        assertEquals("The interface is busy", failure(studio.startRecording()));
        assertEquals(RecordState.IDLE, studio.recordState());
        assertEquals(false, stub.last("setMetronome").arg(0), "no click is left running");

        // the engine fails while finishing the file
        stub.on("recordStart", a -> {
            try {
                Files.write(((RecordRequest) a[0]).processedPath(), new byte[9000]);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return new RecordStartResult(true, "", false, 48000);
        });
        stub.on("recordStop", a -> new RecordResult(false, "The disk is full", null, null, 0, 0, 0, 0, 0, false, List.of(), 0));
        Plan plan = get(studio.startRecording());
        String failed = failure(studio.stopRecording());
        assertTrue(failed.contains("The disk is full"), failed);
        assertEquals(RecordState.IDLE, studio.recordState());
        assertTrue(Files.isRegularFile(plan.audioPath()), "what was captured stays on disk");
        assertEquals(1, guitar.clips.size());

        // and the next take works
        stub.on("recordStop", a -> new RecordResult(true, "", null, plan.audioPath().resolveSibling("Guitar take 02.wav"), 96000, 48000.0, 2.0, 0.0, 0.0, false, List.of(), 0));
        Plan next = get(studio.startRecording());
        assertEquals(2, next.takeNumber());
        assertEquals(1, get(studio.stopRecording()).size());

        projects.closeCurrent();
        assertTrue(failure(studio.startRecording()).contains("project"));
    }

    // ------------------------------------------------------------------ saving
    @Test
    void savesAndAutosavesTheOpenProject() throws Exception {
        Path folder = project.folder();
        assertFalse(get(studio.autosaveNow()), "a clean project is not autosaved");
        timeline.addTrack("Vocals");
        assertTrue(project.dirty());
        assertTrue(get(studio.autosaveNow()));
        assertTrue(Files.isRegularFile(folder.resolve(ProjectStore.AUTOSAVE_FILE)));
        assertEquals(2, ProjectStore.loadAutosave(folder).tracks.size());
        assertEquals(1, ProjectStore.load(folder).tracks.size(), "the saved project is untouched");
        assertFalse(get(studio.autosaveNow()), "nothing new to autosave");
        assertTrue(project.dirty());

        int backups = ProjectStore.backups(folder).size();
        get(studio.save());
        assertFalse(project.dirty());
        assertEquals(2, ProjectStore.load(folder).tracks.size());
        assertFalse(Files.exists(folder.resolve(ProjectStore.AUTOSAVE_FILE)));
        assertEquals(backups + 1, ProjectStore.backups(folder).size());

        // closing the application with unsaved changes leaves an autosave to recover from
        timeline.addTrack("Keys");
        studio.close();
        assertEquals(3, ProjectStore.loadAutosave(folder).tracks.size());
        assertEquals(2, ProjectStore.load(folder).tracks.size());
    }
}
