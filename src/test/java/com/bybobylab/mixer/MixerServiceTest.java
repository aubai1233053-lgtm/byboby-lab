package com.bybobylab.mixer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.EngineStub;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.Timeline;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Mixer moves reach the engine at once, are stored in the project and can be undone. */
class MixerServiceTest {
    private EngineStub stub;
    private Database db;
    private SettingsService settings;
    private AppExecutors executors;
    private MixerService mixer;
    private Project project;
    private Timeline timeline;
    private Track drums, bass;

    @BeforeEach
    void setUp() {
        stub = new EngineStub();
        db = Database.inMemory();
        db.migrate(SettingsService.MIGRATIONS);
        settings = new SettingsService(db, null);
        executors = new AppExecutors();
        mixer = new MixerService(stub.engine, new AudioDeviceService(stub.engine, settings, new EventBus(), executors));
        project = new Project();
        timeline = new Timeline(project);
        drums = timeline.addTrack("Drums");
        bass = timeline.addTrack("Bass");
        mixer.bind(timeline);
    }

    @AfterEach
    void tearDown() {
        executors.close();
        db.close();
    }

    private void assertLastMix(int track, double gain, double pan, boolean mute, boolean solo) {
        EngineStub.Call c = stub.last("sessionSetTrackMix");
        assertEquals(track, c.arg(0));
        assertEquals((float) gain, (float) c.arg(1), 1e-4f);
        assertEquals((float) pan, (float) c.arg(2), 1e-6f);
        assertEquals(mute, c.arg(3));
        assertEquals(solo, c.arg(4));
    }

    @Test
    void faderPanMuteAndSoloCallTheEngineImmediatelyWithTheTrackIndex() {
        mixer.setGainDb(timeline, bass.id, -6.0);
        assertLastMix(1, 0.5012, 0.0, false, false);
        assertEquals(-6.0, bass.gainDb, "and the value is stored in the project");
        mixer.setPan(timeline, bass.id, -0.75);
        assertLastMix(1, 0.5012, -0.75, false, false);
        mixer.setMute(timeline, bass.id, true);
        assertLastMix(1, 0.5012, -0.75, true, false);
        mixer.setSolo(timeline, drums.id, true);
        assertLastMix(0, 1.0, 0.0, false, true);
        mixer.setGainDb(timeline, drums.id, -80.0);
        assertLastMix(0, 0.0, 0.0, false, true);
        mixer.setGainDb(timeline, drums.id, 40.0);
        assertLastMix(0, 3.981, 0.0, false, true);
        assertEquals(6, stub.calls("sessionSetTrackMix").size());
        assertTrue(stub.calls("sessionLoad").isEmpty(), "a mixer move never rebuilds the session");
        assertTrue(project.dirty());

        // a change made by any other control of the same timeline is forwarded too (track header, undo of nothing, ...)
        timeline.setTrackPan(drums.id, 0.5);
        assertLastMix(0, 3.981, 0.5, false, true);
        // no change, no call
        int calls = stub.calls("sessionSetTrackMix").size();
        mixer.setPan(timeline, drums.id, 0.5);
        mixer.setMute(timeline, "no such track", true);
        assertEquals(calls, stub.calls("sessionSetTrackMix").size());

        // the index follows the track when the order changes
        timeline.moveTrack(bass.id, 0);
        mixer.setGainDb(timeline, bass.id, 0.0);
        assertLastMix(0, 1.0, -0.75, true, false);
    }

    @Test
    void faderRideIsOneUndoStepAndPushAllResendsEveryTrack() {
        int depth = timeline.undoDepth();
        for (int i = 1; i <= 50; i++) mixer.setGainDb(timeline, drums.id, -i * 0.5);
        assertEquals(50, stub.calls("sessionSetTrackMix").size(), "every step of the drag is heard");
        assertEquals(depth + 1, timeline.undoDepth());
        timeline.undo();
        assertEquals(0.0, drums.gainDb);

        stub.clear();
        mixer.pushAll(project);
        assertEquals(2, stub.calls("sessionSetTrackMix").size());
        mixer.push(project, "no such track");
        assertEquals(2, stub.calls("sessionSetTrackMix").size());
    }

    @Test
    void unboundTimelinesAreNotForwarded() {
        Timeline other = new Timeline(new Project());
        Track t = other.addTrack("X");
        Runnable unbind = mixer.bind(other);
        other.setTrackMute(t.id, true);
        assertEquals(1, stub.calls("sessionSetTrackMix").size());
        unbind.run();
        other.setTrackMute(t.id, false);
        assertEquals(1, stub.calls("sessionSetTrackMix").size());
    }

    @Test
    void masterLevelIsTheEnginesOutputGainAndIsRemembered() {
        assertEquals(-6.0, mixer.masterGainDb(), "the default output level");
        mixer.setMasterGainDb(-3.5);
        assertEquals(-3.5f, stub.last("setOutputGainDb").arg(0));
        assertEquals(-3.5, mixer.masterGainDb());
        assertEquals(-3.5, settings.getDouble(SettingKeys.AUDIO_OUTPUT_GAIN_DB, 0));
        mixer.setMasterGainDb(30);
        assertEquals(6.0f, stub.last("setOutputGainDb").arg(0), "limited to +6 dB");
        mixer.setMasterGainDb(-500);
        assertEquals(-80.0f, stub.last("setOutputGainDb").arg(0));
        assertFalse(stub.names().contains("sessionSetTrackMix"));
        assertEquals(List.of("setOutputGainDb", "setOutputGainDb", "setOutputGainDb"), stub.names());
    }
}
