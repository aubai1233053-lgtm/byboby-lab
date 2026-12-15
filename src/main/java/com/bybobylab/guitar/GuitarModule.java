package com.bybobylab.guitar;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.database.Migration;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.presets.PresetRepository;
import com.bybobylab.presets.PresetService;
import com.bybobylab.tuner.TunerService;

import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.guitar.GuitarUi;
import java.util.List;

/**
 * The guitar part of Byboby-lab: the preset library, the live rig and the GUITAR and PRESETS workspaces.
 *
 * <p>Registers in the context: {@link PresetService}, {@link RigService}, {@link RigLibrary} (for the
 * recording and practice modules), {@link PluginLibrary} (installed VST3 plugins) and - once the user
 * interface exists - {@link RigEditor}.
 */
public final class GuitarModule implements Module {
    private RigService rig;

    @Override public String id() { return "guitar"; }

    @Override public List<Migration> migrations() { return PresetRepository.MIGRATIONS; }

    @Override
    public void start(AppContext context) {
        ImpulseResponseStore impulseResponses = new ImpulseResponseStore(context.paths().impulseResponses());
        PresetService presets = new PresetService(new PresetRepository(context.database()), context.engine().description(), impulseResponses);
        boolean demo = AppContext.demoMode();
        if (demo) DemoContent.seed(presets, context.paths().home().resolve("cache"));
        // a plugin that crashed the previous run is blocked before the stored rig loads it again
        PluginGuard guard = new PluginGuard(context.paths().home().resolve("plugin-guard.json"), context.settings());
        rig = new RigService(context.engine(), context.executors(), context.settings(), context.events(), presets, demo, guard);
        context.register(PluginGuard.class, guard);
        context.register(PresetService.class, presets);
        context.register(RigService.class, rig);
        context.register(RigLibrary.class, new GuitarRigLibrary(presets, rig));
        context.register(PluginLibrary.class, new PluginLibrary(context.engine(), context.settings()));
        TunerService.of(context);
    }

    @Override
    public List<Workspace> createWorkspaces(AppContext context) { return GuitarUi.create(context); }

    @Override
    public void stop() {
        if (rig != null) rig.close();
    }
}
