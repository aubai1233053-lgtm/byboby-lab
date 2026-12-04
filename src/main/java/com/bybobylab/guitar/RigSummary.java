package com.bybobylab.guitar;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.AmpModelDesc;
import com.bybobylab.audio.EngineDescription.CabModelDesc;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Short, human-readable descriptions of a rig (preset browser, inspector, tooltips). */
public final class RigSummary {
    private RigSummary() {}

    /** Name of the rig's amplifier model, e.g. "Brit Stack". */
    public static String ampName(RigModel rig, EngineDescription d) { return ampModel(rig, d).map(AmpModelDesc::name).orElse(rig.amp.model); }

    public static Optional<AmpModelDesc> ampModel(RigModel rig, EngineDescription d) {
        return d.amp().models().stream().filter(m -> m.id().equals(rig.amp.model)).findFirst();
    }

    public static Optional<CabModelDesc> cabModel(RigModel rig, EngineDescription d) {
        return d.cabinet().models().stream().filter(m -> m.id().equals(rig.cab.model)).findFirst();
    }

    /** "Brit Stack" or "Amplifier off". */
    public static String amp(RigModel rig, EngineDescription d) { return rig.amp.enabled ? ampName(rig, d) : "Amplifier off"; }

    /** "4x12 British, Dynamic mic", "IR: Vintage 30" or "Cabinet off". */
    public static String cabinet(RigModel rig, EngineDescription d) {
        if (!rig.cab.enabled) return "Cabinet off";
        if (!rig.cab.irPath.isEmpty()) return "IR: " + ImpulseResponseStore.displayName(rig.cab.irPath);
        return cabModel(rig, d).map(CabModelDesc::name).orElse(rig.cab.model) + ", " + rig.cab.micType + " mic";
    }

    /** Effect names of one section in signal order; bypassed pedals are included only when asked for. */
    public static List<String> pedalNames(RigModel rig, EngineDescription d, boolean post, boolean includeBypassed) {
        List<String> names = new ArrayList<>();
        for (RigModel.Pedal p : rig.pedals) {
            if (p.post != post || (!p.enabled && !includeBypassed)) continue;
            names.add(d.effect(p.type).map(EffectDesc::name).orElse(p.type));
        }
        return names;
    }

    /** The whole signal chain on one line: "Noise Gate > Overdrive > Brit Stack > 4x12 British > Delay > Reverb". */
    public static String chain(RigModel rig, EngineDescription d) {
        List<String> parts = new ArrayList<>(pedalNames(rig, d, false, true));
        if (rig.amp.enabled) parts.add(ampName(rig, d));
        if (rig.cab.enabled) {
            parts.add(rig.cab.irPath.isEmpty() ? cabModel(rig, d).map(CabModelDesc::name).orElse(rig.cab.model)
                    : "IR " + ImpulseResponseStore.displayName(rig.cab.irPath));
        }
        parts.addAll(pedalNames(rig, d, true, true));
        return parts.isEmpty() ? "Direct (no processing)" : String.join("  ›  ", parts);
    }
}
