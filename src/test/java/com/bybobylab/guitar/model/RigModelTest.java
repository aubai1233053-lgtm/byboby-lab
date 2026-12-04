package com.bybobylab.guitar.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.NativeAudioEngine;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.core.Json;
import java.util.List;
import org.junit.jupiter.api.Test;

class RigModelTest {
    private final EngineDescription d = EngineDescription.bundled();

    @Test
    void defaultRigIsCompleteAndRoundTrips() {
        RigModel rig = RigModel.defaultRig(d);
        assertTrue(rig.pedals.isEmpty());
        assertEquals(8, rig.amp.params.size());
        assertEquals(5.0f, rig.amp.params.get("gain"));
        RigModel back = RigModel.fromJson(rig.toJson());
        assertTrue(back.normalise(d).isEmpty());
        assertEquals(rig.toJson(), back.toJson());
    }

    @Test
    void newPedalsCarryDefaultsAndTimeEffectsGoAfterTheAmp() {
        RigModel.Pedal od = RigModel.newPedal(d, "overdrive");
        assertFalse(od.post);
        assertEquals(4, od.params.size());
        assertTrue(RigModel.newPedal(d, "reverb").post);
        assertTrue(RigModel.newPedal(d, "delay").post);
        assertNotEquals(od.id, RigModel.newPedal(d, "overdrive").id);
        assertThrows(IllegalArgumentException.class, () -> RigModel.newPedal(d, "nope"));
    }

    @Test
    void engineJsonUsesIndexesInDescriptorOrder() {
        RigModel rig = RigModel.defaultRig(d);
        RigModel.Pedal delay = RigModel.newPedal(d, "delay");
        delay.params.put("time", 500f);
        delay.params.put("sync", 1f);
        rig.pedals.add(RigModel.newPedal(d, "compressor"));
        rig.pedals.add(delay);
        rig.amp.model = "metal";
        rig.amp.params.put("gain", 8.5f);
        rig.cab.model = "4x12-metal";
        rig.cab.micType = "Ribbon";
        JsonNode j = Json.parse(rig.toEngineJson(d));
        assertEquals(2, j.path("slots").size());
        assertEquals("delay", j.path("slots").get(1).path("type").asText());
        assertTrue(j.path("slots").get(1).path("post").asBoolean());
        JsonNode params = j.path("slots").get(1).path("params");
        assertEquals(500.0, params.get(d.effect("delay").orElseThrow().paramIndex("time")).asDouble());
        assertEquals(1.0, params.get(d.effect("delay").orElseThrow().paramIndex("sync")).asDouble());
        assertEquals(d.amp().modelIndex("metal"), j.path("amp").path("model").asInt());
        assertEquals(8.5, j.path("amp").path("params").get(0).asDouble());
        assertEquals(d.cabinet().modelIndex("4x12-metal"), j.path("cab").path("model").asInt());
        assertEquals(2, j.path("cab").path("micType").asInt());
        assertEquals(1, rig.engineSlotOf(d, delay.id));
        assertEquals(-1, rig.engineSlotOf(d, "missing"));
        assertEquals(j.path("cab").toString(), rig.cabinetEngineJson(d));
    }

    @Test
    void normaliseRepairsDamagedRigs() {
        RigModel rig = RigModel.fromJson("{\"pedals\":[{\"type\":\"overdrive\",\"params\":{\"drive\":99,\"bogus\":1}},{\"type\":\"gone\"},"
                + "{\"type\":\"tremolo\",\"params\":{\"waveform\":1.4}}],\"amp\":{\"model\":\"unknown-amp\",\"params\":{\"gain\":-3}},"
                + "\"cab\":{\"model\":\"nope\",\"micType\":\"Laser\",\"micPosition\":7,\"levelDb\":99}}");
        List<String> repairs = rig.normalise(d);
        assertFalse(repairs.isEmpty());
        assertEquals(2, rig.pedals.size());
        assertEquals(10.0f, rig.pedals.get(0).params.get("drive"));       // clamped
        assertFalse(rig.pedals.get(0).params.containsKey("bogus"));        // unknown parameter dropped
        assertEquals(4, rig.pedals.get(0).params.size());                  // missing ones filled in
        assertEquals(1.0f, rig.pedals.get(1).params.get("waveform"));      // choices are whole numbers
        assertEquals("clean", rig.amp.model);
        assertEquals(0.0f, rig.amp.params.get("gain"));
        assertEquals("1x12-open", rig.cab.model);
        assertEquals("Dynamic", rig.cab.micType);
        assertEquals(1.0f, rig.cab.micPosition);
        assertEquals(12.0f, rig.cab.levelDb);
        assertTrue(rig.normalise(d).isEmpty());  // stable after one pass
    }

    @Test
    void copyIsDeep() {
        RigModel rig = RigModel.defaultRig(d);
        rig.pedals.add(RigModel.newPedal(d, "fuzz"));
        RigModel copy = rig.copy();
        copy.pedals.get(0).params.put("fuzz", 1f);
        copy.amp.params.put("gain", 9f);
        copy.cab.irPath = "x.wav";
        assertEquals(6.5f, rig.pedals.get(0).params.get("fuzz"));
        assertEquals(5.0f, rig.amp.params.get("gain"));
        assertEquals("", rig.cab.irPath);
        assertEquals(rig.pedals.get(0).id, copy.pedals.get(0).id);
    }

    @Test
    void everyEffectTypeIsAcceptedByTheRealEngine() {
        assumeTrue(NativeLibrary.load(), "native library not built");
        NativeAudioEngine engine = new NativeAudioEngine();
        RigModel rig = RigModel.defaultRig(engine.description());
        for (EngineDescription.EffectDesc e : engine.description().effects()) rig.pedals.add(RigModel.newPedal(engine.description(), e.type()));
        for (EngineDescription.AmpModelDesc amp : engine.description().amp().models()) {
            rig.amp.model = amp.id();
            assertEquals("", engine.setRig(rig.toEngineJson(engine.description())), amp.id());
        }
        for (EngineDescription.CabModelDesc cab : engine.description().cabinet().models()) {
            rig.cab.model = cab.id();
            assertEquals("", engine.setCabinet(rig.cabinetEngineJson(engine.description())), cab.id());
        }
    }
}
