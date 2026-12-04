package com.bybobylab.guitar;

import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import java.util.List;
import java.util.Optional;

/** {@link RigLibrary} backed by the preset library and the live rig. */
public final class GuitarRigLibrary implements RigLibrary {
    private final PresetService presets;
    private final RigService rig;

    public GuitarRigLibrary(PresetService presets, RigService rig) {
        this.presets = presets;
        this.rig = rig;
    }

    @Override
    public List<NamedRig> presets() { return presets.all().stream().map(GuitarRigLibrary::named).toList(); }

    @Override
    public Optional<NamedRig> find(String id) { return presets.find(id).map(GuitarRigLibrary::named); }

    @Override
    public RigModel currentRig() { return rig.current(); }

    @Override
    public String currentRigName() { return rig.currentName(); }

    private static NamedRig named(Preset p) { return new NamedRig(p.id(), p.name(), p.category(), p.builtIn(), p.rig()); }
}
