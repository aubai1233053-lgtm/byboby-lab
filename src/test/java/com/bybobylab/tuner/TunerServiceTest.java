package com.bybobylab.tuner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.TunerReading;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.tuner.TunerService.Analysis;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The tuner's settings, the mute while a tuner view is open, and what a frequency means for a tuning. */
class TunerServiceTest {
    private Database db;
    private SettingsService settings;
    private NullAudioEngine engine;
    private EventBus events;
    private TunerService tuner;

    @BeforeEach
    void setUp() {
        db = Database.inMemory();
        db.migrate(SettingsService.MIGRATIONS);
        settings = new SettingsService(db, null);
        engine = new NullAudioEngine();
        events = new EventBus();
        tuner = new TunerService(engine, settings, events);
    }

    @AfterEach
    void tearDown() { db.close(); }

    private static Tuning tuning(String id) { return Tuning.byId(id).orElseThrow(); }

    @Test
    void defaultsAndSettingsAreRemembered() {
        assertEquals(Tuning.standard(), tuner.tuning());
        assertEquals(440.0, tuner.reference());
        assertTrue(tuner.muteWhileTuning());

        AtomicInteger changes = new AtomicInteger();
        Runnable remove = tuner.addChangeListener(changes::incrementAndGet);
        tuner.setTuning(tuning("drop-c"));
        tuner.setTuning(tuning("drop-c"));  // no change, no notice
        tuner.setReference(441.6);          // whole hertz
        tuner.setMuteWhileTuning(false);
        assertEquals(3, changes.get());
        remove.run();
        tuner.setTuning(tuning("drop-d"));
        assertEquals(3, changes.get(), "a removed listener hears nothing");

        TunerService again = new TunerService(engine, settings, events);
        assertEquals("drop-d", again.tuning().id());
        assertEquals(442.0, again.reference());
        assertFalse(again.muteWhileTuning());

        tuner.setReference(400);
        assertEquals(Notes.MIN_REFERENCE, tuner.reference());
        settings.put(TunerService.KEY_REFERENCE, 999.0);
        assertEquals(Notes.MAX_REFERENCE, tuner.reference(), "a stored value out of range is clamped");
        settings.put(TunerService.KEY_TUNING, "no-such-tuning");
        assertEquals(Tuning.standard(), tuner.tuning());
    }

    @Test
    void theGuitarIsMutedOnlyWhileATunerViewIsOpen() {
        Object guitarView = new Object(), practiceView = new Object();
        assertFalse(engine.tunerMuted());
        tuner.viewOpened(guitarView);
        assertTrue(engine.tunerMuted());
        assertTrue(tuner.muting());
        tuner.viewOpened(practiceView);
        tuner.viewClosed(guitarView);
        assertTrue(engine.tunerMuted(), "another tuner view is still open");
        tuner.viewClosed(practiceView);
        assertFalse(engine.tunerMuted());
        assertFalse(tuner.anyViewOpen());

        tuner.setMuteWhileTuning(false);
        tuner.viewOpened(guitarView);
        assertFalse(engine.tunerMuted(), "with muting off the guitar stays audible");
        tuner.setMuteWhileTuning(true);
        assertTrue(engine.tunerMuted(), "switching muting on applies at once");
        tuner.setMuteWhileTuning(false);
        assertFalse(engine.tunerMuted());
    }

    @Test
    void theMuteIsSentAgainAfterTheDeviceRestarts() {
        tuner.viewOpened(this);
        engine.setTunerMute(false);  // a restarted engine has forgotten it
        events.publish(new AudioDeviceService.EngineStarted(null));
        assertTrue(engine.tunerMuted());
    }

    @Test
    void readingsComeFromTheEngine() {
        assertFalse(tuner.read().hasPitch());
        engine.setSimulatedTunerReading(new TunerReading(110.0, 0.97, -18));
        assertEquals(110.0, tuner.read().hz());
    }

    @Test
    void aFrequencyIsPlacedOnTheNearestStringAndNote() {
        Analysis a = TunerService.analyse(110.0, Tuning.standard(), 440);
        assertEquals(45, a.midi());
        assertEquals(1, a.string(), "A is the 5th string, index 1 from the lowest");
        assertEquals(45, a.stringMidi());
        assertTrue(a.inTune());
        assertTrue(a.onString());

        Analysis d = TunerService.analyse(73.42, tuning("drop-d"), 440);
        assertEquals(0, d.string());
        assertEquals(38, d.stringMidi());
        assertTrue(d.onString());
        assertTrue(d.inTune());

        // an E on the low string of drop D: the needle shows E in tune, the string is two semitones sharp
        Analysis e = TunerService.analyse(82.41, tuning("drop-d"), 440);
        assertEquals(40, e.midi());
        assertTrue(e.inTune());
        assertEquals(0, e.string());
        assertEquals(200.0, e.stringCents(), 1.0);
        assertFalse(e.onString());

        Analysis slightlyFlat = TunerService.analyse(Notes.frequency(40 - 0.1, 440), Tuning.standard(), 440);
        assertEquals(-10.0, slightlyFlat.cents(), 1.0e-6);
        assertEquals(-10.0, slightlyFlat.stringCents(), 1.0e-6);
        assertFalse(slightlyFlat.inTune());
        assertTrue(slightlyFlat.onString());

        Analysis chromatic = TunerService.analyse(261.63, tuning(Tuning.CHROMATIC), 440);
        assertEquals(60, chromatic.midi());
        assertEquals(-1, chromatic.string());
        assertFalse(chromatic.onString());
    }

    @Test
    void theReferencePitchShiftsTheCents() {
        tuner.setReference(442);
        Analysis a = tuner.analyse(440.0);
        assertEquals(69, a.midi());
        assertEquals(-7.85, a.cents(), 0.05);
        assertFalse(a.inTune());
        assertTrue(tuner.analyse(442.0).inTune());
    }

    @Test
    void guitarAndPracticeShareOneTuner(@TempDir Path home) {
        try (AppContext context = AppContext.forTests(home, List.of())) {
            TunerService first = TunerService.of(context);
            assertSame(first, TunerService.of(context));
            assertSame(first, context.get(TunerService.class));
        }
    }
}
