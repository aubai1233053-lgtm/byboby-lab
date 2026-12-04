package com.bybobylab.practice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.EngineDescription.DrumPatternDesc;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.settings.SettingsService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The practice drums: pattern, level and fills are remembered; the drums only play while PRACTICE is showing. */
class DrumServiceTest {
    private Database db;
    private SettingsService settings;
    private NullAudioEngine engine;
    private AppExecutors executors;
    private PracticeService practice;
    private DrumService drums;

    @BeforeEach
    void setUp() {
        db = Database.inMemory();
        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        migrations.addAll(PracticeTakeRepository.MIGRATIONS);
        db.migrate(migrations);
        settings = new SettingsService(db, null);
        engine = new NullAudioEngine();
        executors = new AppExecutors();
        practice = new PracticeService(engine, settings, new PracticeTakeRepository(db), executors);
        drums = new DrumService(engine, settings, practice);
    }

    @AfterEach
    void tearDown() {
        executors.close();
        db.close();
    }

    private long count(String call) { return engine.calls().stream().filter(call::equals).count(); }

    @Test
    void thePatternsComeFromTheEngine() {
        List<DrumPatternDesc> patterns = drums.patterns();
        assertEquals(10, patterns.size());
        assertTrue(drums.available());
        assertEquals(List.of("rock", "four", "groove16", "halftime", "shuffle", "ballad68", "thrash", "gallop", "double", "blast"),
                patterns.stream().map(DrumPatternDesc::id).toList());
        for (DrumPatternDesc p : patterns) {
            assertFalse(p.name().isBlank(), p.id());
            assertFalse(p.summary().isBlank(), p.id());
            assertTrue(p.beatsPerBar() > 0 && p.stepsPerBeat() > 0, p.id());
        }
        assertEquals(6, patterns.get(5).beatsPerBar(), "the 6/8 ballad counts six eighth notes");
        assertEquals("rock", drums.pattern().id(), "the first pattern is the default");
        assertEquals(-6.0, drums.volumeDb());
        assertTrue(drums.fills());
        assertFalse(drums.on());
    }

    @Test
    void patternLevelAndFillsAreRememberedAndSent() {
        drums.activate();
        drums.setPattern("gallop");
        assertEquals("gallop", drums.pattern().id());
        assertEquals(7, engine.drumsPattern());
        drums.setPattern("polka");
        assertEquals("gallop", drums.pattern().id(), "an unknown pattern is ignored");

        drums.setVolumeDb(100);
        assertEquals(DrumService.MAX_DB, drums.volumeDb());
        assertEquals((float) DrumService.MAX_DB, engine.drumsDb());
        drums.setVolumeDb(-100);
        assertEquals(DrumService.MIN_DB, drums.volumeDb());
        assertEquals((float) DrumService.MIN_DB, engine.drumsDb());
        drums.setVolumeDb(-9);
        assertEquals(-9f, engine.drumsDb());

        drums.setFills(false);
        assertFalse(engine.drumsFills());
        drums.setFills(true);
        assertTrue(engine.drumsFills());
        drums.setFills(false);

        DrumService again = new DrumService(engine, settings, practice);
        assertEquals("gallop", again.pattern().id());
        assertEquals(-9.0, again.volumeDb());
        assertFalse(again.fills());
        assertFalse(again.on(), "the drums always start stopped");

        settings.put(DrumService.KEY_PATTERN, "removed-pattern");
        assertEquals("rock", drums.pattern().id(), "a stored pattern the engine no longer has falls back to the first");
    }

    @Test
    void theDrumsOnlyPlayWhilePracticeIsShowing() {
        drums.setOn(true);
        assertTrue(drums.on());
        assertFalse(engine.drumsOn(), "not on the practice page: the engine is told to stay silent");

        drums.activate();
        assertTrue(engine.drumsOn());
        assertTrue(drums.isActive());

        drums.setOn(false);
        assertFalse(engine.drumsOn());
        drums.setOn(true);
        assertTrue(engine.drumsOn());

        drums.deactivate();
        assertFalse(engine.drumsOn());
        assertFalse(drums.on(), "leaving practice stops the drums");
        assertFalse(drums.isActive());
        drums.activate();
        assertFalse(engine.drumsOn(), "coming back does not start them again");
    }

    @Test
    void startingTheDrumsSendsThePracticeTempo() {
        long before = count("setTempo");
        drums.activate();
        drums.setVolumeDb(-3);
        assertEquals(before, count("setTempo"));
        drums.setOn(true);
        assertEquals(before + 1, count("setTempo"));
        drums.setOn(false);
        assertEquals(before + 1, count("setTempo"), "stopping needs no tempo");
    }
}
