package com.bybobylab.practice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioTypes.LooperState;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingsService;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The practice looper: memory first, then commands; level and sync are remembered. */
class LooperServiceTest {
    private Database db;
    private SettingsService settings;
    private NullAudioEngine engine;
    private AppExecutors executors;
    private LooperService looper;

    @BeforeEach
    void setUp() {
        db = Database.inMemory();
        db.migrate(SettingsService.MIGRATIONS);
        settings = new SettingsService(db, null);
        engine = new NullAudioEngine();
        executors = new AppExecutors();
        looper = new LooperService(engine, settings, executors);
    }

    @AfterEach
    void tearDown() {
        executors.close();
        db.close();
    }

    private long count(String call) { return engine.calls().stream().filter(call::equals).count(); }

    private int press() throws Exception {
        assertEquals("", looper.press().get(5, TimeUnit.SECONDS));
        return looper.state().state();
    }

    @Test
    void nothingIsSentBeforeTheMemoryExists() {
        assertFalse(looper.enabled());
        assertEquals(LooperState.NO_MEMORY, looper.state().state());
        looper.stop();
        looper.clear();
        looper.undo();
        looper.deactivate();
        assertEquals(0, count("looperCommand"));
        assertEquals(0, count("looperEnable"));
    }

    @Test
    void theMainButtonEnablesTheMemoryThenWalksThroughTheLoop() throws Exception {
        assertEquals(LooperState.RECORDING, press());
        List<String> calls = engine.calls();
        assertTrue(looper.enabled());
        assertTrue(calls.indexOf("looperEnable") >= 0);
        assertTrue(calls.indexOf("looperEnable") < calls.indexOf("looperCommand"), "the memory exists before the first command");

        assertEquals(LooperState.PLAYING, press());
        assertTrue(looper.state().hasLoop());
        assertEquals(LooperState.OVERDUBBING, press());
        assertEquals(LooperState.PLAYING, press());
        assertEquals(1, looper.state().undo(), "an overdub can be taken back");
        looper.undo();
        assertEquals(2, looper.state().undo(), "and put back");
        looper.undo();
        assertEquals(1, looper.state().undo());

        looper.stop();
        assertEquals(LooperState.STOPPED, looper.state().state());
        assertTrue(looper.state().hasLoop(), "stop keeps the loop");
        assertEquals(LooperState.PLAYING, press());
        looper.clear();
        assertEquals(LooperState.EMPTY, looper.state().state());
        assertEquals(1, count("looperEnable"), "the memory is allocated once");
    }

    @Test
    void levelAndSyncAreRememberedAndSent() throws Exception {
        assertEquals(0.0, looper.levelDb());
        assertTrue(looper.sync());
        looper.setLevelDb(-4.5);
        assertEquals(-4.5f, engine.looperDb());
        looper.setLevelDb(40);
        assertEquals(LooperService.MAX_DB, looper.levelDb());
        assertEquals((float) LooperService.MAX_DB, engine.looperDb());
        looper.setLevelDb(-80);
        assertEquals(LooperService.MIN_DB, looper.levelDb());
        looper.setSync(false);
        assertFalse(engine.looperSync());

        LooperService again = new LooperService(engine, settings, executors);
        assertEquals(LooperService.MIN_DB, again.levelDb());
        assertFalse(again.sync());

        // a fresh engine receives the stored settings as soon as the memory is enabled
        NullAudioEngine fresh = new NullAudioEngine();
        settings.put(LooperService.KEY_DB, -12.0);
        LooperService onFresh = new LooperService(fresh, settings, executors);
        assertEquals("", onFresh.enable().get(5, TimeUnit.SECONDS));
        assertEquals(-12f, fresh.looperDb());
        assertFalse(fresh.looperSync());
        assertEquals("", onFresh.enable().get(5, TimeUnit.SECONDS));
        assertEquals(1, fresh.calls().stream().filter("looperEnable"::equals).count());
    }

    @Test
    void leavingPracticeStopsPlaybackButKeepsTheLoop() throws Exception {
        looper.activate();
        assertTrue(looper.isActive());
        press();
        press();
        assertEquals(LooperState.PLAYING, looper.state().state());
        looper.deactivate();
        assertFalse(looper.isActive());
        assertEquals(LooperState.STOPPED, looper.state().state());
        assertTrue(looper.state().hasLoop());

        long levels = count("looperSetLevelDb");
        looper.activate();
        assertEquals(levels + 1, count("looperSetLevelDb"), "coming back sends the settings again");
        assertEquals(LooperState.STOPPED, looper.state().state(), "but does not start playback");
    }
}
