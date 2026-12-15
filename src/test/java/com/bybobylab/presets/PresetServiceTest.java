package com.bybobylab.presets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.database.Database;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.testutil.TestAudio;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The preset library: user presets in SQLite, built-in protection, favourites, search, files. */
class PresetServiceTest {
    private static final String CLEAN = Preset.BUILT_IN_PREFIX + "clean-studio";

    private final EngineDescription d = EngineDescription.bundled();
    @TempDir Path dir;
    private Database db;
    private PresetService presets;
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void open() {
        db = new Database(dir.resolve("presets.db"));
        db.migrate(PresetRepository.MIGRATIONS);
        presets = service();
        presets.addChangeListener(() -> events.add("changed"));
    }

    @AfterEach
    void close() { db.close(); }

    private PresetService service() {
        return new PresetService(new PresetRepository(db), d, new ImpulseResponseStore(dir.resolve("impulse-responses")));
    }

    private RigModel fuzzRig() {
        RigModel rig = RigModel.defaultRig(d);
        rig.pedals.add(RigModel.newPedal(d, "fuzz"));
        rig.pedals.add(RigModel.newPedal(d, "delay"));
        rig.amp.model = "blues";
        rig.amp.params.put("gain", 8.5f);
        return rig;
    }

    // ------------------------------------------------------------------ CRUD
    @Test
    void createSaveRenameDeleteAndSurviveARestart() {
        int builtIn = presets.builtIns().size();
        assertEquals(builtIn, presets.all().size());
        Preset created = presets.create("  My Fuzz  ", "Fuzz", "thick", List.of("loud", "Loud", " ", "doom"), fuzzRig());
        assertEquals("My Fuzz", created.name());
        assertEquals(List.of("loud", "doom"), created.tags());
        assertFalse(created.builtIn());
        assertEquals(1, events.size());
        assertEquals(created.id(), presets.find(created.id()).orElseThrow().id());
        assertEquals("My Fuzz", presets.findByName("my fuzz").orElseThrow().name());
        assertEquals(builtIn + 1, presets.all().size());
        assertTrue(presets.all().get(0).builtIn(), "built-in presets come first");
        assertEquals("My Fuzz", presets.all().get(builtIn).name());

        RigModel changed = created.rig();
        changed.amp.params.put("gain", 2f);
        changed.pedals.remove(1);
        Preset saved = presets.saveRig(created.id(), changed);
        assertEquals(2f, saved.rig().amp.params.get("gain"));
        assertEquals(1, saved.rig().pedals.size());
        assertEquals(8.5f, created.rig().amp.params.get("gain"), "a preset record is immutable");

        Preset renamed = presets.rename(created.id(), "Fuzz Two");
        assertEquals("Fuzz Two", renamed.name());
        assertEquals(created.id(), renamed.id());
        Preset detailed = presets.updateDetails(created.id(), "Stoner", "thicker", List.of("riff"));
        assertEquals("Stoner", detailed.category());
        assertEquals(List.of("riff"), detailed.tags());
        presets.setFavourite(created.id(), true);

        PresetService reopened = service();  // everything came from the database
        Preset stored = reopened.find(created.id()).orElseThrow();
        assertEquals("Fuzz Two", stored.name());
        assertEquals("Stoner", stored.category());
        assertEquals("thicker", stored.description());
        assertEquals(List.of("riff"), stored.tags());
        assertTrue(stored.favourite());
        assertEquals(saved.rig().toJson(), stored.rig().toJson());

        presets.delete(created.id());
        assertTrue(presets.find(created.id()).isEmpty());
        assertTrue(service().find(created.id()).isEmpty());
        assertEquals(builtIn, presets.all().size());
        assertThrows(PresetException.class, () -> presets.delete(created.id()));
        assertThrows(PresetException.class, () -> presets.saveRig("no-such-id", fuzzRig()));
    }

    @Test
    void namesAreUniqueAndValidated() {
        presets.create("Mine", "", "", List.of(), fuzzRig());
        assertThrows(PresetException.class, () -> presets.create("mine", "", "", List.of(), fuzzRig()));
        assertThrows(PresetException.class, () -> presets.create("Clean Studio", "", "", List.of(), fuzzRig()), "built-in names are taken too");
        assertThrows(PresetException.class, () -> presets.create("   ", "", "", List.of(), fuzzRig()));
        assertThrows(PresetException.class, () -> presets.create("x".repeat(81), "", "", List.of(), fuzzRig()));
        Preset other = presets.create("Other", "", "", List.of(), fuzzRig());
        assertThrows(PresetException.class, () -> presets.rename(other.id(), "MINE"));
        assertEquals("other", presets.rename(other.id(), "other").name(), "renaming to a different case of its own name is allowed");
        assertEquals("Mine 2", presets.uniqueName("Mine"));
        assertEquals("Clean Studio 2", presets.uniqueName("Clean Studio"));
        assertEquals("Fresh", presets.uniqueName("Fresh"));
    }

    @Test
    void storedRigsAreNormalised() {
        RigModel broken = fuzzRig();
        broken.amp.params.put("gain", 99f);
        broken.amp.model = "does-not-exist";
        RigModel.Pedal unknown = new RigModel.Pedal();
        unknown.type = "gone";
        broken.pedals.add(unknown);
        Preset p = presets.create("Repaired", "", "", List.of(), broken);
        assertEquals(10f, p.rig().amp.params.get("gain"));
        assertEquals("clean", p.rig().amp.model);
        assertEquals(2, p.rig().pedals.size());
        assertEquals(List.of(), p.rig().normalise(d));
        assertEquals("does-not-exist", broken.amp.model, "the caller's rig is not touched");
    }

    // ------------------------------------------------------------------ built-in rules
    @Test
    void builtInPresetsAreReadOnlyButCanBeDuplicatedAndFavoured() {
        Preset clean = presets.find(CLEAN).orElseThrow();
        assertTrue(clean.builtIn());
        PresetException rename = assertThrows(PresetException.class, () -> presets.rename(CLEAN, "Mine"));
        assertTrue(rename.getMessage().contains("Built-in"), rename.getMessage());
        assertThrows(PresetException.class, () -> presets.delete(CLEAN));
        assertThrows(PresetException.class, () -> presets.saveRig(CLEAN, fuzzRig()));
        assertThrows(PresetException.class, () -> presets.updateDetails(CLEAN, "x", "y", List.of()));
        assertEquals("Clean Studio", presets.find(CLEAN).orElseThrow().name());
        assertTrue(events.isEmpty(), "refused operations change nothing");

        Preset copy = presets.duplicate(CLEAN, null);
        assertFalse(copy.builtIn());
        assertEquals("Clean Studio copy", copy.name());
        assertEquals(clean.category(), copy.category());
        assertEquals(clean.rig().toJson(), copy.rig().toJson());
        assertNotEquals(clean.id(), copy.id());
        assertEquals("Clean Studio copy 2", presets.duplicate(CLEAN, " ").name());
        assertEquals("Stage Clean", presets.duplicate(copy.id(), "Stage Clean").name());
        assertThrows(PresetException.class, () -> presets.duplicate(CLEAN, "Stage Clean"));
        presets.rename(copy.id(), "My Clean");  // the copy is an ordinary user preset
        presets.delete(copy.id());

        presets.setFavourite(CLEAN, true);
        assertTrue(presets.find(CLEAN).orElseThrow().favourite());
        assertTrue(service().find(CLEAN).orElseThrow().favourite(), "favourite marks of built-in presets are stored");
        presets.setFavourite(CLEAN, false);
        assertFalse(presets.all().get(0).favourite());
    }

    // ------------------------------------------------------------------ search
    @Test
    void searchMatchesNamesTagsCategoriesAndWhatARigContains() {
        Preset mine = presets.create("Garage Wall", "Fuzz", "for the rehearsal room", List.of("loud"), fuzzRig());
        assertEquals(presets.all().size(), presets.search("", null, false).size());
        assertEquals(presets.all().size(), presets.search(null, "", false).size());
        assertEquals(List.of("Garage Wall"), names(presets.search("garage", null, false)));
        assertEquals(List.of("Garage Wall"), names(presets.search("REHEARSAL loud", null, false)), "every word must match, in any field");
        assertTrue(presets.search("garage metal", null, false).isEmpty());
        assertTrue(names(presets.search("fuzz", null, false)).containsAll(List.of("Fuzz Stoner", "Garage Wall")));
        assertTrue(names(presets.search("wah", null, false)).contains("Funk Wah"));
        assertTrue(names(presets.search("tweed", null, false)).contains("Garage Wall"), "finds the amplifier model of a rig");
        assertTrue(names(presets.search("4x12 metal", null, false)).contains("Modern Metal"), "finds the cabinet of a rig");
        assertTrue(presets.search("user", null, false).stream().noneMatch(Preset::builtIn));
        assertTrue(presets.search("zzzz-nothing", null, false).isEmpty());

        List<Preset> metal = presets.search("", "metal", false);
        assertFalse(metal.isEmpty());
        assertTrue(metal.stream().allMatch(p -> p.category().equals("Metal")));
        assertEquals(List.of("Fuzz Stoner", "Garage Wall"), names(presets.search("", "Fuzz", false)));

        assertTrue(presets.search("", null, true).isEmpty());
        presets.setFavourite(mine.id(), true);
        presets.setFavourite(CLEAN, true);
        assertEquals(List.of("Clean Studio", "Garage Wall"), names(presets.search("", null, true)));
        assertEquals(List.of("Garage Wall"), names(presets.search("fuzz", null, true)));

        List<String> categories = presets.categories();
        assertEquals("Clean", categories.get(0));
        assertTrue(categories.containsAll(List.of("Blues", "Rock", "Metal", "Ambient", "Lead", "Acoustic", "Bass", "Fuzz")));
        presets.create("Odd", "Experimental", "", List.of(), fuzzRig());
        assertEquals("Experimental", presets.categories().get(presets.categories().size() - 1));
        assertEquals(presets.categories().size(), presets.categories().stream().distinct().count());
    }

    private static List<String> names(List<Preset> list) { return list.stream().map(Preset::name).toList(); }

    // ------------------------------------------------------------------ import / export
    @Test
    void exportAndImportRoundTrip() throws Exception {
        Preset original = presets.create("Round Trip", "Fuzz", "there and back", List.of("a", "b"), fuzzRig());
        Path file = dir.resolve("out").resolve("round trip" + PresetFile.EXTENSION);
        presets.exportPreset(original.id(), file);
        com.fasterxml.jackson.databind.JsonNode envelope = com.bybobylab.core.Json.parse(Files.readString(file));
        assertEquals(PresetFile.FORMAT, envelope.path("format").asText());
        assertEquals(PresetFile.FORMAT_VERSION, envelope.path("formatVersion").asInt());
        assertEquals("Round Trip", envelope.path("name").asText());
        assertEquals("fuzz", envelope.path("rig").path("pedals").get(0).path("type").asText());

        PresetService.ImportResult again = presets.importPreset(file);
        assertEquals("Round Trip 2", again.preset().name(), "the original still exists, so the import is numbered");
        assertEquals(1, again.repairs().size());
        assertEquals(original.rig().toJson(), again.preset().rig().toJson());
        assertEquals("Fuzz", again.preset().category());
        assertEquals("there and back", again.preset().description());
        assertEquals(List.of("a", "b"), again.preset().tags());
        assertFalse(again.preset().builtIn());

        presets.delete(original.id());
        presets.delete(again.preset().id());
        PresetService.ImportResult clean = presets.importPreset(file);
        assertEquals("Round Trip", clean.preset().name());
        assertEquals(List.of(), clean.repairs());
        assertEquals(clean.preset().rig().toJson(), service().find(clean.preset().id()).orElseThrow().rig().toJson(), "imports are stored");

        // built-in presets can be exported and come back as user presets
        Path builtIn = dir.resolve("clean" + PresetFile.EXTENSION);
        presets.exportPreset(CLEAN, builtIn);
        Preset imported = presets.importPreset(builtIn).preset();
        assertEquals("Clean Studio 2", imported.name());
        assertEquals(presets.find(CLEAN).orElseThrow().rig().toJson(), imported.rig().toJson());
    }

    @Test
    void damagedFilesAreRejectedOrRepairedAndReported() throws Exception {
        int before = presets.all().size();
        assertThrows(PresetException.class, () -> presets.importPreset(dir.resolve("missing.bybobylabpreset")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("garbage", "this is not json {")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("empty", "")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("array", "[1, 2, 3]")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("other", "{\"name\":\"x\",\"rig\":{}}")), "no format marker");
        assertThrows(PresetException.class, () -> presets.importPreset(write("norig", "{\"format\":\"bybobylab-preset\",\"formatVersion\":1,\"name\":\"x\"}")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("badrig",
                "{\"format\":\"bybobylab-preset\",\"formatVersion\":1,\"name\":\"x\",\"rig\":{\"pedals\":\"not a list\"}}")));
        assertThrows(PresetException.class, () -> presets.importPreset(write("noversion", "{\"format\":\"bybobylab-preset\",\"name\":\"x\",\"rig\":{}}")));
        PresetException newer = assertThrows(PresetException.class,
                () -> presets.importPreset(write("future", "{\"format\":\"bybobylab-preset\",\"formatVersion\":99,\"name\":\"x\",\"rig\":{}}")));
        assertTrue(newer.getMessage().contains("newer version"), newer.getMessage());
        assertEquals(before, presets.all().size(), "a rejected file adds nothing");

        // a readable but wrong rig is repaired, and every repair is reported
        PresetService.ImportResult r = presets.importPreset(write("Hand Edited", "{\"format\":\"bybobylab-preset\",\"formatVersion\":1,\"category\":\"Odd\","
                + "\"tags\":[\"x\",\"x\",\"\"],\"rig\":{\"pedals\":[{\"id\":\"same\",\"type\":\"overdrive\",\"params\":{\"drive\":99}},"
                + "{\"id\":\"same\",\"type\":\"vanished-effect\"},{\"id\":\"same\",\"type\":\"reverb\",\"post\":true,\"params\":{\"type\":2.4}}],"
                + "\"amp\":{\"model\":\"valve-king\",\"params\":{\"gain\":-5}},\"cab\":{\"model\":\"1x1\",\"micType\":\"Laser\",\"levelDb\":50}}}"));
        assertEquals("Hand Edited", r.preset().name(), "the file name stands in for a missing preset name");
        assertEquals(List.of("x"), r.preset().tags());
        assertTrue(r.repairs().size() >= 6, r.repairs().toString());
        RigModel rig = r.preset().rig();
        assertEquals(2, rig.pedals.size());
        assertNotEquals(rig.pedals.get(0).id, rig.pedals.get(1).id);
        assertEquals(10f, rig.pedals.get(0).params.get("drive"));
        assertEquals(2f, rig.pedals.get(1).params.get("type"));
        assertEquals("clean", rig.amp.model);
        assertEquals(12f, rig.cab.levelDb);
        assertEquals(List.of(), rig.normalise(d));
    }

    private Path write(String name, String text) throws Exception { return Files.writeString(dir.resolve(name + PresetFile.EXTENSION), text); }

    // ------------------------------------------------------------------ impulse responses
    @Test
    void impulseResponsesAreCopiedIntoTheStoreSoPresetsDoNotDependOnTheOriginal() throws Exception {
        Path original = TestAudio.writeTone(dir.resolve("downloads").resolve("My Cab.wav"));
        Path stored = presets.importImpulseResponse(original);
        assertTrue(presets.impulseResponses().contains(stored));
        assertEquals("My Cab.wav", stored.getFileName().toString());
        assertEquals(-1L, Files.mismatch(original, stored));
        assertEquals(stored, presets.importImpulseResponse(original), "the same file is not copied twice");
        assertEquals(stored, presets.importImpulseResponse(stored), "a file that is already in the store stays where it is");

        // a rig that still points at the original location is adopted when it is saved
        RigModel rig = fuzzRig();
        rig.cab.irPath = original.toString();
        Preset p = presets.create("With IR", "", "", List.of(), rig);
        assertEquals(stored.toString(), p.rig().cab.irPath);
        Files.delete(original);
        assertTrue(Files.isRegularFile(Path.of(service().find(p.id()).orElseThrow().rig().cab.irPath)));

        // export / import on the same machine keeps the IR ...
        Path file = dir.resolve("with-ir" + PresetFile.EXTENSION);
        presets.exportPreset(p.id(), file);
        presets.delete(p.id());
        PresetService.ImportResult same = presets.importPreset(file);
        assertEquals(stored.toString(), same.preset().rig().cab.irPath);
        assertEquals(List.of(), same.repairs());

        // ... a preset from another machine is relinked by file name when the IR is in the store ...
        String foreign = Files.readString(file).replace(stored.toString().replace("\\", "\\\\"), "Z:\\\\somewhere else\\\\My Cab.wav");
        assertTrue(foreign.contains("somewhere else"));
        PresetService.ImportResult relinked = presets.importPreset(write("foreign", foreign));
        assertEquals(stored.toString(), relinked.preset().rig().cab.irPath);
        assertTrue(relinked.repairs().stream().anyMatch(s -> s.contains("relinked")), relinked.repairs().toString());

        // ... and falls back to the built-in cabinet, saying so, when it is not
        PresetService.ImportResult lost = presets.importPreset(write("lost", foreign.replace("My Cab.wav", "Unknown Cab.wav")));
        assertEquals("", lost.preset().rig().cab.irPath);
        assertTrue(lost.repairs().stream().anyMatch(s -> s.contains("Unknown Cab.wav") && s.contains("built-in cabinet")), lost.repairs().toString());
        assertTrue(names(presets.search("impulse my cab", null, false)).contains("With IR"));
    }

    @Test
    void theImpulseResponseStoreKeepsDifferentFilesApartAndRejectsNonAudio() throws Exception {
        ImpulseResponseStore store = presets.impulseResponses();
        Path a = TestAudio.writeSineWav(dir.resolve("a").resolve("cab.wav"), 100, 0.5, 0.05, 48000, 1);
        Path b = TestAudio.writeSineWav(dir.resolve("b").resolve("cab.wav"), 900, 0.5, 0.05, 48000, 1);
        Path first = store.importFile(a), second = store.importFile(b);
        assertEquals("cab.wav", first.getFileName().toString());
        assertEquals("cab (2).wav", second.getFileName().toString());
        assertEquals(second, store.importFile(b));
        assertEquals(java.util.Set.of(first, second), java.util.Set.copyOf(store.list()));
        assertEquals(first, store.findByFileName("cab.wav").orElseThrow());
        assertTrue(store.findByFileName("nope.wav").isEmpty());
        assertThrows(PresetException.class, () -> store.importFile(Files.writeString(dir.resolve("notes.txt"), "hello")));
        assertThrows(PresetException.class, () -> store.importFile(Files.write(dir.resolve("empty.wav"), new byte[0])));
        assertThrows(PresetException.class, () -> store.importFile(dir.resolve("missing.wav")));
        assertEquals("Vintage 4x12", ImpulseResponseStore.displayName("C:\\irs\\Vintage 4x12.wav"));
        assertEquals("Vintage 4x12", ImpulseResponseStore.displayName("/home/me/Vintage 4x12.flac"));
        assertEquals("", ImpulseResponseStore.displayName(""));
    }

    @Test
    void theImpulseResponseStoreListsALibraryInSubfoldersWithItsFolders() throws Exception {
        ImpulseResponseStore store = presets.impulseResponses();
        Path top = store.importFile(TestAudio.writeSineWav(dir.resolve("src").resolve("Top.wav"), 100, 0.5, 0.05, 48000, 1));
        Path deep = TestAudio.writeSineWav(store.directory().resolve("Green 4x12").resolve("57 Mic").resolve("cone 1.wav"), 300, 0.5, 0.05, 48000, 1);
        Files.writeString(store.directory().resolve("Green 4x12").resolve("readme.txt"), "not audio");
        assertEquals(List.of(deep, top), store.list());
        assertEquals(List.of("Green 4x12", "57 Mic"), store.folders(deep));
        assertEquals(List.of(), store.folders(top));
        assertEquals(List.of(), store.folders(dir.resolve("elsewhere.wav")));
        assertEquals(deep, store.findByFileName("cone 1.wav").orElseThrow());
        assertEquals(deep, store.importFile(deep));  // already in the store: used where it is
    }
}
