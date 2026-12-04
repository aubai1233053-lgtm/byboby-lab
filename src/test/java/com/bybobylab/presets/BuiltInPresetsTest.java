package com.bybobylab.presets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.NativeAudioEngine;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.guitar.model.RigModel;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The presets that ship with the application. */
class BuiltInPresetsTest {
    private final EngineDescription d = EngineDescription.bundled();
    private final BuiltInPresets.Loaded loaded = BuiltInPresets.load(d);
    private final Map<String, Preset> byName = loaded.presets().stream().collect(Collectors.toMap(Preset::name, Function.identity()));

    private static boolean has(Preset p, String type) { return p.rig().pedals.stream().anyMatch(x -> x.type.equals(type)); }

    @Test
    void everyBundledPresetLoadsWithoutASingleRepair() {
        assertEquals(List.of(), loaded.problems());
        assertEquals(BuiltInPresets.index().size(), loaded.presets().size());
        assertTrue(loaded.presets().size() >= 15);
        for (Preset p : loaded.presets()) {
            assertTrue(p.builtIn(), p.name());
            assertTrue(p.id().startsWith(Preset.BUILT_IN_PREFIX), p.id());
            assertFalse(p.category().isEmpty(), p.name());
            assertFalse(p.description().isEmpty(), p.name());
            assertFalse(p.tags().isEmpty(), p.name());
            RigModel rig = p.rig();
            assertEquals(List.of(), rig.normalise(d), p.name());
            // the stored form is already complete: normalising a round-tripped copy changes nothing either
            RigModel again = RigModel.fromJson(rig.toJson());
            assertEquals(List.of(), again.normalise(d), p.name());
            assertEquals(rig.toJson(), again.toJson(), p.name());
            Set<String> pedalIds = new HashSet<>();
            for (RigModel.Pedal pedal : rig.pedals) assertTrue(pedalIds.add(pedal.id), p.name() + " repeats a pedal id");
        }
    }

    @Test
    void theRequiredPresetsExist() {
        for (String name : List.of("Clean Studio", "Warm Blues", "Classic Rock", "Crunch", "Heavy Distortion", "Modern Metal", "Ambient Guitar",
                "Dreamy Chorus", "Lead Sustain", "Acoustic Simulation", "Funk Wah", "Fuzz Stoner", "Octave Riff", "Spring Surf", "Bass DI")) {
            assertTrue(byName.containsKey(name), name);
        }
        assertEquals(loaded.presets().size(), byName.size(), "names are unique");
        assertEquals(loaded.presets().size(), loaded.presets().stream().map(Preset::id).distinct().count(), "ids are unique");
    }

    @Test
    void presetsAreGenuinelyDifferentConfigurations() {
        Set<String> engineForms = new HashSet<>();
        Set<String> structures = new HashSet<>();
        for (Preset p : loaded.presets()) {
            RigModel rig = p.rig();
            assertTrue(engineForms.add(rig.toEngineJson(d)), p.name() + " is identical to another preset");
            structures.add(rig.pedals.stream().map(x -> x.type + (x.post ? "+" : "-")).collect(Collectors.joining(",")) + "|" + rig.amp.model + "|" + rig.cab.model);
            assertTrue(rig.pedals.size() >= 2, p.name() + " should be more than an amplifier");
        }
        assertEquals(loaded.presets().size(), structures.size(), "no two presets share pedals, amplifier and cabinet");
        // together the presets use every effect and every amplifier model the engine has
        Set<String> usedEffects = loaded.presets().stream().flatMap(p -> p.rig().pedals.stream()).map(x -> x.type).collect(Collectors.toSet());
        assertEquals(d.effects().stream().map(EffectDesc::type).collect(Collectors.toSet()), usedEffects);
        Set<String> usedAmps = loaded.presets().stream().map(p -> p.rig().amp.model).collect(Collectors.toSet());
        assertEquals(d.amp().models().size(), usedAmps.size());
    }

    @Test
    void highGainPresetsHaveANoiseGateInFront() {
        for (String name : List.of("Heavy Distortion", "Modern Metal", "Lead Sustain", "Fuzz Stoner", "Octave Riff")) {
            RigModel rig = byName.get(name).rig();
            assertEquals("noisegate", rig.pedals.get(0).type, name);
            assertFalse(rig.pedals.get(0).post, name);
            assertTrue(rig.pedals.get(0).enabled, name);
        }
        assertEquals("metal", byName.get("Modern Metal").rig().amp.model);
    }

    @Test
    void acousticSimulationUsesTheBodyFilterWithoutAnAmplifier() {
        Preset p = byName.get("Acoustic Simulation");
        RigModel rig = p.rig();
        assertFalse(rig.amp.enabled);
        assertTrue(rig.cab.enabled);
        assertEquals("acoustic-body", rig.cab.model);
        assertEquals("", rig.cab.irPath);
        assertTrue(has(p, "parametriceq"));
        assertTrue(has(p, "compressor"));
        assertTrue(has(p, "reverb"));
    }

    @Test
    void characteristicSettingsAreWhatTheNamesPromise() {
        assertTrue(has(byName.get("Funk Wah"), "wah"));
        assertTrue(byName.get("Funk Wah").rig().pedals.stream().filter(x -> x.type.equals("wah")).findFirst().orElseThrow().params.get("sensitivity") > 0f);
        assertTrue(has(byName.get("Fuzz Stoner"), "fuzz"));
        assertTrue(has(byName.get("Octave Riff"), "octaver"));
        assertEquals("bass", byName.get("Bass DI").rig().amp.model);
        assertEquals(2f, byName.get("Spring Surf").rig().pedals.stream().filter(x -> x.type.equals("reverb")).findFirst().orElseThrow().params.get("type"));
        assertEquals(3f, byName.get("Ambient Guitar").rig().pedals.stream().filter(x -> x.type.equals("reverb")).findFirst().orElseThrow().params.get("type"));
        assertTrue(has(byName.get("Dreamy Chorus"), "chorus"));
        assertTrue(has(byName.get("Lead Sustain"), "sustainer"));
        // time effects sit after the amplifier, gain effects in front
        for (Preset p : loaded.presets()) {
            for (RigModel.Pedal pedal : p.rig().pedals) {
                String category = d.effect(pedal.type).orElseThrow().category();
                if (category.equals("Time")) assertTrue(pedal.post, p.name() + ": " + pedal.type);
                if (category.equals("Drive")) assertFalse(pedal.post, p.name() + ": " + pedal.type);
            }
        }
    }

    @Test
    void artistPresetsExistWithMetallicaAsTheLargestGroup() {
        Map<String, Long> perArtist = loaded.presets().stream().collect(Collectors.groupingBy(Preset::category, Collectors.counting()));
        assertTrue(perArtist.getOrDefault("Metallica", 0L) >= 8, "Metallica: " + perArtist.get("Metallica"));
        for (String artist : List.of("Megadeth", "Slipknot", "Radiohead", "Deftones")) {
            long count = perArtist.getOrDefault(artist, 0L);
            assertTrue(count >= 3, artist + ": " + count);
            assertTrue(count < perArtist.get("Metallica"), artist + " must stay a smaller group than Metallica");
        }
        for (String name : List.of("Master of Puppets - Rhythm", "Enter Sandman - Rhythm", "Enter Sandman - Wah Lead", "One - Clean Intro",
                "Nothing Else Matters - Clean", "Holy Wars - Rhythm", "Duality - Rhythm", "Creep - Verse Clean", "My Own Summer - Rhythm")) {
            assertTrue(byName.containsKey(name), name);
        }
        assertTrue(has(byName.get("Enter Sandman - Wah Lead"), "wah"));

        Set<String> artists = Set.of("Metallica", "Megadeth", "Slipknot", "Radiohead", "Deftones");
        Set<String> highGainAmps = Set.of("classicrock", "modernrock", "highgain", "metal");
        for (Preset p : loaded.presets()) {
            if (!artists.contains(p.category())) continue;
            assertTrue(p.tags().contains(p.category().toLowerCase(java.util.Locale.ROOT)), p.name() + " is tagged with its artist");
            RigModel rig = p.rig();
            // a driven amplifier or a distortion pedal hisses between notes: every such tone starts with a gate
            boolean highGain = highGainAmps.contains(rig.amp.model) || has(p, "distortion") || has(p, "fuzz");
            if (highGain) {
                assertEquals("noisegate", rig.pedals.get(0).type, p.name());
                assertFalse(rig.pedals.get(0).post, p.name());
                assertTrue(rig.pedals.get(0).enabled, p.name());
            } else {
                assertTrue(Set.of("clean", "vintage").contains(rig.amp.model), p.name());
            }
        }
    }

    @Test
    void everyBuiltInPresetIsAcceptedByTheRealEngine() {
        assumeTrue(NativeLibrary.load(), "native library not built");
        NativeAudioEngine engine = new NativeAudioEngine();
        BuiltInPresets.Loaded real = BuiltInPresets.load(engine.description());
        assertEquals(List.of(), real.problems());
        for (Preset p : real.presets()) {
            RigModel rig = p.rig();
            assertEquals("", engine.setRig(rig.toEngineJson(engine.description())), p.name());
            assertEquals("", engine.setCabinet(rig.cabinetEngineJson(engine.description())), p.name());
        }
    }
}
