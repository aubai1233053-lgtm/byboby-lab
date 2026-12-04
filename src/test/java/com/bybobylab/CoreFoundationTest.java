package com.bybobylab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.DeviceInfo;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.Meters;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.EventBus;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.settings.SettingsService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Database, settings, context and engine-description foundations. */
class CoreFoundationTest {

    @Test
    void migrationsApplyOncePerModuleInOrder() {
        try (Database db = Database.inMemory()) {
            List<Migration> first = List.of(new Migration("demo", 1, "create", "CREATE TABLE demo (id INTEGER PRIMARY KEY, name TEXT)"));
            db.migrate(first);
            db.migrate(first);  // idempotent
            assertEquals(1, db.schemaVersion("demo"));
            List<Migration> second = new ArrayList<>(first);
            second.add(new Migration("demo", 2, "add column", "ALTER TABLE demo ADD COLUMN extra TEXT", "INSERT INTO demo (name, extra) VALUES ('a', 'b')"));
            db.migrate(second);
            assertEquals(2, db.schemaVersion("demo"));
            assertEquals(0, db.schemaVersion("other"));
            int rows = db.read(c -> {
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM demo WHERE extra = 'b'")) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertEquals(1, rows);
        }
    }

    @Test
    void failedWriteRollsBackCompletely() {
        try (Database db = Database.inMemory()) {
            db.migrate(List.of(new Migration("demo", 1, "create", "CREATE TABLE demo (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")));
            assertThrows(RuntimeException.class, () -> db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO demo (name) VALUES ('kept?')");
                    st.executeUpdate("INSERT INTO demo (name) VALUES (NULL)");  // violates NOT NULL
                }
            }));
            int rows = db.read(c -> {
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM demo")) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertEquals(0, rows);
            // nested writes join the outer transaction
            db.write(c -> db.write(inner -> {
                try (Statement st = inner.createStatement()) {
                    st.executeUpdate("INSERT INTO demo (name) VALUES ('nested')");
                }
            }));
        }
    }

    @Test
    void settingsPersistAndNotify(@TempDir Path dir) {
        Path file = dir.resolve("s.db");
        List<String> changes = new ArrayList<>();
        try (Database db = new Database(file)) {
            db.migrate(SettingsService.MIGRATIONS);
            SettingsService s = new SettingsService(db, null);
            s.addListener((k, v) -> changes.add(k + "=" + v));
            assertEquals(7, s.getInt("missing", 7));
            s.put("a.int", 42);
            s.put("a.double", 0.25);
            s.put("a.bool", true);
            s.put("a.text", "héllo \"quoted\"");
            s.put("a.int", 42);  // unchanged: no second notification
            s.remove("a.bool");
            assertEquals(List.of("a.int=42", "a.double=0.25", "a.bool=true", "a.text=héllo \"quoted\"", "a.bool=null"), changes);
            s.put("bad.number", "abc");
            assertEquals(3, s.getInt("bad.number", 3));
            assertEquals(1.5, s.getDouble("bad.number", 1.5));
        }
        try (Database db = new Database(file)) {
            db.migrate(SettingsService.MIGRATIONS);
            SettingsService s = new SettingsService(db, null);
            assertEquals(42, s.getInt("a.int", 0));
            assertEquals(0.25, s.getDouble("a.double", 0));
            assertFalse(s.contains("a.bool"));
            assertEquals("héllo \"quoted\"", s.getString("a.text", ""));
        }
    }

    @Test
    void bundledEngineDescriptionIsComplete() {
        EngineDescription d = EngineDescription.bundled();
        assertEquals(17, d.effects().size());
        assertEquals(8, d.amp().models().size());
        assertEquals(8, d.amp().params().size());
        assertTrue(d.cabinet().models().size() >= 9);
        assertEquals(3, d.cabinet().microphones().size());
        assertEquals(10, d.eqFrequencies().size());
        for (String type : List.of("distortion", "overdrive", "fuzz", "reverb", "delay", "chorus", "flanger", "phaser", "tremolo", "compressor",
                "sustainer", "noisegate", "parametriceq", "wah", "pitchshifter", "octaver", "limiter")) {
            assertTrue(d.effect(type).isPresent(), type);
        }
        EngineDescription.EffectDesc reverb = d.effect("reverb").orElseThrow();
        assertEquals(0, reverb.paramIndex("type"));
        assertTrue(reverb.params().get(0).isChoice());
        assertEquals(List.of("Room", "Hall", "Spring", "Ambient"), reverb.params().get(0).choices());
        assertEquals(-1, reverb.paramIndex("nope"));
        assertTrue(d.effect("delay").orElseThrow().params().get(4).isToggle());
        // the Java meter constants must match the layout the engine reports
        Map<String, Integer> m = d.meters();
        assertEquals(Meters.COUNT, m.get("count"));
        assertEquals(Meters.INPUT_PEAK, m.get("inputPeak"));
        assertEquals(Meters.INPUT_CLIP, m.get("inputClip"));
        assertEquals(Meters.RAW_INPUT_PEAK, m.get("rawInputPeak"));
        assertEquals(Meters.GUITAR_L, m.get("guitarL"));
        assertEquals(Meters.MUSIC_L, m.get("musicL"));
        assertEquals(Meters.SESSION_L, m.get("sessionL"));
        assertEquals(Meters.MASTER_L, m.get("masterL"));
        assertEquals(Meters.MASTER_CLIP, m.get("masterClip"));
        assertEquals(Meters.LIMITER_DB, m.get("limiterDb"));
        assertEquals(Meters.CPU_LOAD, m.get("cpuLoad"));
        assertEquals(Meters.DROPOUTS, m.get("dropouts"));
        assertEquals(Meters.AMP_ACTIVITY, m.get("ampActivity"));
        assertEquals(Meters.SLOT_ACTIVITY, m.get("slotActivity"));
        assertEquals(Meters.TRACK_PEAKS, m.get("trackPeaks"));
    }

    @Test
    void contextStartsModulesAndRegistersServices(@TempDir Path dir) {
        List<String> log = new ArrayList<>();
        Module module = new Module() {
            @Override public String id() { return "demo"; }

            @Override public List<Migration> migrations() { return List.of(new Migration("demo", 1, "t", "CREATE TABLE demo_t (id INTEGER)")); }

            @Override
            public void start(AppContext context) {
                context.register(StringBuilder.class, new StringBuilder("service"));
                log.add("start");
            }

            @Override public void stop() { log.add("stop"); }
        };
        try (AppContext ctx = AppContext.forTests(dir, List.of(module))) {
            assertEquals("service", ctx.get(StringBuilder.class).toString());
            assertTrue(ctx.find(String.class).isEmpty());
            assertThrows(IllegalStateException.class, () -> ctx.get(String.class));
            assertThrows(IllegalStateException.class, () -> ctx.register(StringBuilder.class, new StringBuilder()));
            assertEquals(1, ctx.database().schemaVersion("demo"));
            assertFalse(ctx.engine().isAvailable());
            assertTrue(Files.exists(ctx.paths().database()));
        }
        assertEquals(List.of("start", "stop"), log);
    }

    @Test
    void eventBusDeliversByTypeAndUnsubscribes() {
        EventBus bus = new EventBus();
        List<Object> seen = new ArrayList<>();
        Runnable off = bus.subscribe(String.class, seen::add);
        bus.subscribe(Integer.class, i -> { throw new IllegalStateException("a failing handler must not stop delivery"); });
        bus.subscribe(Integer.class, seen::add);
        bus.publish("a");
        bus.publish(5);
        off.run();
        bus.publish("b");
        assertEquals(List.of("a", 5), seen);
    }

    @Test
    void bufferPresetsFollowTheDriver() {
        Map<String, Integer> shared = AudioDeviceService.bufferPresets("wasapi", false, 48000, null);
        assertEquals(List.of("Low Latency", "Balanced", "Stable"), List.copyOf(shared.keySet()));
        assertEquals(480, shared.get("Balanced"));
        assertEquals(256, AudioDeviceService.bufferPresets("wasapi", true, 48000, null).get("Balanced"));
        assertEquals(512, AudioDeviceService.bufferPresets("wasapi", true, 96000, null).get("Balanced"));
        DeviceInfo asio = new DeviceInfo("asio", "id", "Driver", true, true, false, false, true, "", 2, 2, List.of(), List.of(), List.of(48000), 48000,
                48, 2048, 528, List.of(48, 96, 144, 528, 1056, 2048));
        Map<String, Integer> p = AudioDeviceService.bufferPresets("asio", false, 48000, asio);
        assertEquals(48, p.get("Low Latency"));   // snapped to sizes the driver offers
        assertEquals(144, p.get("Balanced"));
        assertEquals(1056, p.get("Stable"));
    }

    @Test
    void nullEngineRecordsWhatItIsAskedToDo(@TempDir Path dir) throws Exception {
        NullAudioEngine e = new NullAudioEngine();
        assertNotNull(e.description());
        Path file = Files.write(dir.resolve("song.wav"), new byte[44]);
        assertFalse(e.musicOpen(dir.resolve("missing.wav"), true, 0).ok());
        assertTrue(e.musicOpen(file, true, 0).ok());
        e.simulateMusicAdvance(10);
        assertEquals(10.0, e.musicState().position());
        e.musicQueueNext(file);
        int serial = e.musicState().serial();
        e.simulateTrackEnd();
        assertEquals(serial + 1, e.musicState().serial());
        e.simulateTrackEnd();
        assertTrue(e.musicState().ended());
        e.setRig("{\"slots\":[]}");
        assertEquals("{\"slots\":[]}", e.lastRig());
        assertTrue(e.calls().containsAll(List.of("musicOpen", "musicQueueNext", "setRig")));
        assertFalse(e.openDevice(com.bybobylab.audio.AudioTypes.DeviceConfig.defaultOutput()).ok());
        assertEquals("{\"a\":1}", Json.write(Map.of("a", 1)));
        assertTrue(Json.parse("not json").isMissingNode());
    }
}
