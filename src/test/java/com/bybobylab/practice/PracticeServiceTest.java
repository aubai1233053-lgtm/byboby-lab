package com.bybobylab.practice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.AudioTypes.RecordRequest;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.testutil.TestAudio;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PracticeServiceTest {
    @TempDir Path dir;
    private Database db;
    private SettingsService settings;
    private NullAudioEngine engine;
    private AppExecutors executors;
    private PracticeService service;

    @BeforeEach
    void setUp() {
        db = Database.inMemory();
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(PracticeTakeRepository.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        settings.put(SettingKeys.PRACTICE_FOLDER, dir.resolve("takes").toString());
        engine = new NullAudioEngine();
        executors = new AppExecutors();
        service = new PracticeService(engine, settings, new PracticeTakeRepository(db), executors);
    }

    @AfterEach
    void tearDown() {
        executors.close();
        db.close();
    }

    @Test
    void speedAndLoopOnlyReachTheEngineWhileActive() {
        service.setSpeed(0.75, true);
        service.setLoop(true, 10, 20);
        assertFalse(engine.calls().contains("musicSetSpeed"));
        assertFalse(engine.calls().contains("musicSetLoop"));
        service.activate();
        assertTrue(engine.calls().contains("musicSetSpeed"));
        assertTrue(engine.calls().contains("musicSetLoop"));
        assertTrue(engine.calls().contains("setMetronome"));
        assertEquals(0.75, service.speed());
        service.setSpeed(9.0, false);
        assertEquals(PracticeService.MAX_SPEED, service.speed());
        service.setSpeed(0.1, false);
        assertEquals(PracticeService.MIN_SPEED, service.speed());
        assertFalse(service.preservePitch());
        // persisted for the next start
        PracticeService again = new PracticeService(engine, settings, new PracticeTakeRepository(db), executors);
        assertEquals(PracticeService.MIN_SPEED, again.speed());
        assertFalse(again.preservePitch());
        int before = engine.calls().size();
        service.deactivate();
        assertTrue(engine.calls().size() > before);
        assertFalse(service.isActive());
    }

    @Test
    void loopIsNormalisedAndTooShortRegionsSwitchItOff() {
        service.activate();
        service.setLoop(true, 30, 12);  // reversed
        assertTrue(service.loopOn());
        assertEquals(12.0, service.loopStart());
        assertEquals(30.0, service.loopEnd());
        service.setLoop(true, 5.0, 5.1);
        assertFalse(service.loopOn());
        service.clearLoop();
        assertFalse(service.loopOn());
    }

    @Test
    void aTakeIsRecordedWithoutTheTransportAndStoredInTheHistory() throws Exception {
        Path backing = TestAudio.writeTone(dir.resolve("backing.wav"));
        engine.setSimulateRecording(true);
        engine.musicOpen(backing, true, 12.5);
        service.activate();
        service.setSpeed(1.0, true);

        PracticeService.StartResult started = service.startTake(backing, "Band - Song: Live?", "Classic Rock").get();
        assertTrue(started.ok(), started.error());
        assertTrue(service.recording());
        RecordRequest request = engine.lastRecordRequest();
        assertFalse(request.withTransport());  // the multitrack session must not move
        assertEquals(0, request.countInBeats());
        assertNotNull(request.processedPath());
        assertNotNull(request.diPath());       // DI recording is on by default
        assertEquals(24, request.bitDepth());
        assertTrue(request.processedPath().getFileName().toString().endsWith("_guitar.wav"));
        assertFalse(request.processedPath().getFileName().toString().contains(":"));
        assertFalse(service.startTake(backing, "x", "y").get().ok());  // one take at a time

        engine.setNextRecordResult(new RecordResult(true, "", request.diPath(), request.processedPath(), 96000, 48000, 2.0, 0, 0.012, true, List.of(), 0));
        settings.put(SettingKeys.RECORDING_LATENCY_OFFSET_MS, 3);
        Optional<PracticeTake> take = service.stopTake().get();
        assertTrue(take.isPresent());
        assertFalse(service.recording());
        PracticeTake t = take.get();
        assertEquals("Band - Song: Live?", t.backingTitle());
        assertEquals(backing, t.backingPath());
        assertEquals(12.5, t.backingPosition(), 1.0e-9);
        assertEquals(2.0, t.seconds());
        assertEquals("Classic Rock", t.rigName());
        assertEquals(0.015, t.latencySeconds(), 1.0e-9);  // driver-reported 12 ms + 3 ms manual offset
        assertEquals(1, service.takes().size());
        assertEquals(t.id(), service.takes().get(0).id());

        // a loopback-measured latency takes precedence over the driver's figure
        settings.put(SettingKeys.AUDIO_MEASURED_LATENCY_MS, 20.0);
        assertTrue(service.startTake(null, "", "").get().ok());
        PracticeTake second = service.stopTake().get().orElseThrow();
        assertEquals(0.023, second.latencySeconds(), 1.0e-9);
        assertNull(second.backingPath());
        assertEquals(0.0, second.backingPosition());
        assertEquals(2, service.takes().size());

        service.setNote(second, "tight ending");
        assertEquals("tight ending", service.takes().stream().filter(x -> x.id() == second.id()).findFirst().orElseThrow().note());
        assertTrue(Files.exists(second.processedPath()));
        service.deleteTake(second, true);
        assertFalse(Files.exists(second.processedPath()));
        assertEquals(1, service.takes().size());
    }

    @Test
    void recordingFailuresAndEmptyTakesAreReportedNotStored() throws Exception {
        PracticeService.StartResult failed = service.startTake(null, "", "").get();  // engine without a device
        assertFalse(failed.ok());
        assertFalse(failed.error().isEmpty());
        assertFalse(service.recording());
        assertTrue(service.stopTake().get().isEmpty());

        engine.setSimulateRecording(true);
        settings.put(SettingKeys.RECORDING_RECORD_DI, false);
        assertTrue(service.startTake(null, "", "").get().ok());
        RecordRequest request = engine.lastRecordRequest();
        assertNull(request.diPath());
        engine.setNextRecordResult(new RecordResult(true, "", null, request.processedPath(), 480, 48000, 0.01, 0, 0, false, List.of(), 0));
        assertTrue(service.stopTake().get().isEmpty());  // a hundredth of a second is not a take
        assertFalse(Files.exists(request.processedPath()));
        assertTrue(service.takes().isEmpty());
    }

    @Test
    void reviewSessionAlignsTheTakeWithItsBackingTrack() throws Exception {
        Path backing = TestAudio.writeTone(dir.resolve("b.wav")), guitar = TestAudio.writeTone(dir.resolve("g.wav"));
        PracticeTake take = new PracticeTake(1, 0, "Song", backing, 42.0, 1.0, 8.0, guitar, null, "Rig", 0.02, "");
        assertTrue(PracticeService.canReviewWithBacking(take));
        JsonNode j = Json.parse(PracticeService.reviewSessionJson(take, 1.0, 0.5));
        assertEquals(2, j.path("tracks").size());
        JsonNode takeClip = j.path("tracks").get(0).path("clips").get(0), backingClip = j.path("tracks").get(1).path("clips").get(0);
        assertEquals(guitar.toAbsolutePath().toString(), takeClip.path("file").asText());
        assertEquals(0.02, takeClip.path("offset").asDouble(), 1.0e-9);
        assertEquals(42.0, backingClip.path("offset").asDouble(), 1.0e-9);
        assertEquals(8.0, backingClip.path("length").asDouble(), 1.0e-9);
        assertEquals(0.5, j.path("tracks").get(1).path("gain").asDouble(), 1.0e-9);

        // a take played at another speed cannot be lined up again: it is replayed on its own
        PracticeTake slowed = new PracticeTake(2, 0, "Song", backing, 42.0, 0.75, 8.0, guitar, null, "Rig", 0.02, "");
        assertFalse(PracticeService.canReviewWithBacking(slowed));
        assertEquals(1, Json.parse(PracticeService.reviewSessionJson(slowed, 1.0, 0.5)).path("tracks").size());
        PracticeTake gone = new PracticeTake(3, 0, "Song", dir.resolve("deleted.wav"), 0, 1.0, 8.0, guitar, null, "", 0, "");
        assertFalse(PracticeService.canReviewWithBacking(gone));
    }

    @Test
    void fileNamesAreSafeAndReadable() {
        LocalDateTime t = LocalDateTime.of(2026, 12, 2, 14, 15, 30);
        assertEquals("20261202-141530_AC DC - Back In Black", PracticeService.fileStem(t, "AC/DC - Back In Black"));
        assertEquals("20261202-141530_practice", PracticeService.fileStem(t, "  "));
        assertEquals("20261202-141530_practice", PracticeService.fileStem(t, null));
        assertTrue(PracticeService.fileStem(t, "x".repeat(200)).length() <= 16 + 60);
    }
}
