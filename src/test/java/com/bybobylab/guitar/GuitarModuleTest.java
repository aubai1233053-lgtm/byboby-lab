package com.bybobylab.guitar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.guitar.RigLibrary.NamedRig;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The module as the application starts it (headless): registered services and the {@link RigLibrary} other modules use. */
class GuitarModuleTest {
    private final EngineDescription d = EngineDescription.bundled();

    @Test
    void theModuleRegistersItsServicesAndRestoresTheRigAcrossRestarts(@TempDir Path home) {
        String saved;
        try (AppContext context = AppContext.forTests(home, List.of(new GuitarModule()))) {
            assertEquals("guitar", context.modules().get(0).id());
            assertEquals(1, context.database().schemaVersion("guitar"));
            RigService rig = context.get(RigService.class);
            PresetService presets = context.get(PresetService.class);
            assertTrue(context.find(RigEditor.class).isEmpty(), "the editor belongs to the user interface and is registered with the workspaces");
            assertEquals("Clean Studio", rig.currentName(), "a normal first start never loads the demo preset");
            assertTrue(presets.userPresets().isEmpty(), "and seeds no demo content");
            assertTrue(rig.awaitEngineIdle(5000));
            NullAudioEngine engine = (NullAudioEngine) context.engine();
            assertEquals(rig.current().toEngineJson(d), engine.lastRig());

            rig.loadPreset(Preset.BUILT_IN_PREFIX + "fuzz-stoner");
            rig.setAmpParam("gain", 3.25f);
            Preset mine = presets.create("Kept", "Fuzz", "", List.of("x"), rig.current());
            rig.markSaved(mine.id(), mine.name());
            rig.addPedal("limiter", true, -1);
            saved = rig.current().toJson();
        }
        try (AppContext context = AppContext.forTests(home, List.of(new GuitarModule()))) {
            RigService rig = context.get(RigService.class);
            assertEquals("Kept", rig.currentName());
            assertTrue(rig.isModified());
            assertEquals(saved, rig.current().toJson());
            assertEquals("Kept", context.get(PresetService.class).find(rig.currentPresetId()).orElseThrow().name());
            assertTrue(rig.awaitEngineIdle(5000));
            assertEquals(rig.current().toEngineJson(d), ((NullAudioEngine) context.engine()).lastRig());
        }
    }

    @Test
    void theRigLibraryShowsPresetsAndTheLiveRigToOtherModules(@TempDir Path home) {
        try (AppContext context = AppContext.forTests(home, List.of(new GuitarModule()))) {
            RigLibrary library = context.get(RigLibrary.class);
            RigService rig = context.get(RigService.class);
            PresetService presets = context.get(PresetService.class);
            assertSame(library, context.get(RigLibrary.class));

            List<NamedRig> all = library.presets();
            assertEquals(presets.all().size(), all.size());
            assertTrue(all.get(0).builtIn());
            assertEquals("Clean Studio", all.get(0).name());
            assertEquals("Clean", all.get(0).category());
            for (NamedRig named : all) assertEquals(List.of(), named.rig().normalise(d), named.name());

            Preset mine = presets.create("Track Tone", "Rock", "", List.of(), presets.find(Preset.BUILT_IN_PREFIX + "crunch").orElseThrow().rig());
            List<NamedRig> withMine = library.presets();
            assertEquals(all.size() + 1, withMine.size());
            NamedRig last = withMine.get(withMine.size() - 1);
            assertEquals("Track Tone", last.name());
            assertFalse(last.builtIn());
            assertEquals(mine.id(), last.id());
            assertEquals(mine.rig().toJson(), library.find(mine.id()).orElseThrow().rig().toJson());
            assertTrue(library.find("no-such-id").isEmpty());

            // rigs handed out are private copies
            NamedRig crunch = library.find(Preset.BUILT_IN_PREFIX + "crunch").orElseThrow();
            crunch.rig().amp.params.put("gain", 0f);
            crunch.rig().pedals.clear();
            assertEquals(7f, library.find(crunch.id()).orElseThrow().rig().amp.params.get("gain"));

            assertEquals("Clean Studio", library.currentRigName());
            assertEquals(rig.current().toJson(), library.currentRig().toJson());
            rig.load(RigModel.defaultRig(d), "");
            rig.addPedal("overdrive");
            assertEquals("", library.currentRigName());
            assertEquals(1, library.currentRig().pedals.size());
            library.currentRig().pedals.clear();
            assertEquals(1, rig.current().pedals.size());
            rig.loadPreset(mine.id());
            assertEquals("Track Tone", library.currentRigName());
        }
    }
}
