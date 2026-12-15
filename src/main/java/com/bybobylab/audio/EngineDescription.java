package com.bybobylab.audio;

import com.bybobylab.core.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Everything the engine offers, as reported by the engine itself: effect types with their parameters,
 * amplifier models, cabinet models, equaliser bands and the meter layout. The user interface is built
 * from this description, so a control can never exist without real processing behind it.
 */
public record EngineDescription(String version, boolean asioCompiled, int maxSlots, int maxTracks, List<EffectDesc> effects,
                                AmpSection amp, CabSection cabinet, List<Float> eqFrequencies, Map<String, Integer> meters,
                                List<DrumPatternDesc> drums, double looperSeconds) {

    public EngineDescription {
        drums = drums == null ? List.of() : List.copyOf(drums);
    }

    /** A practice drum pattern. {@code beatsPerBar} beats of {@code stepsPerBeat} steps each. */
    public record DrumPatternDesc(String id, String name, String summary, int beatsPerBar, int stepsPerBeat) {}

    /** Index of a drum pattern by id, or -1. */
    public int drumIndex(String id) {
        for (int i = 0; i < drums.size(); i++) if (drums.get(i).id().equals(id)) return i;
        return -1;
    }


    /** One parameter of an effect or of the amplifier. {@code kind} is "knob", "toggle" or "choice". */
    public record ParamDesc(String id, String name, float min, float max, float def, String unit, float skew, String kind, List<String> choices) {
        public boolean isToggle() { return "toggle".equals(kind); }

        public boolean isChoice() { return "choice".equals(kind); }

        public float clamp(float v) { return Float.isNaN(v) ? def : Math.max(min, Math.min(max, v)); }
    }

    public record EffectDesc(String type, String name, String category, String color, String summary, List<ParamDesc> params) {
        /** Index of a parameter by id, or -1. */
        public int paramIndex(String id) {
            for (int i = 0; i < params.size(); i++) if (params.get(i).id().equals(id)) return i;
            return -1;
        }

        public float[] defaults() {
            float[] d = new float[params.size()];
            for (int i = 0; i < d.length; i++) d[i] = params.get(i).def();
            return d;
        }
    }

    public record AmpModelDesc(String id, String name, String category, String summary) {}

    public record CabModelDesc(String id, String name, String speakers, String summary) {}

    public record AmpSection(List<AmpModelDesc> models, List<ParamDesc> params) {
        public int modelIndex(String id) {
            for (int i = 0; i < models.size(); i++) if (models.get(i).id().equals(id)) return i;
            return -1;
        }

        public int paramIndex(String id) {
            for (int i = 0; i < params.size(); i++) if (params.get(i).id().equals(id)) return i;
            return -1;
        }
    }

    public record CabSection(List<CabModelDesc> models, List<String> microphones) {
        public int modelIndex(String id) {
            for (int i = 0; i < models.size(); i++) if (models.get(i).id().equals(id)) return i;
            return -1;
        }
    }

    /** Pedal type of a hosted VST3 plugin (the engine's "plugin" slot). */
    public static final String PLUGIN_TYPE = "plugin";

    /**
     * What a plugin pedal is to the rest of the application: an effect with no parameters of its own (the plugin
     * has its own window). It is found by {@link #effect} but is not one of {@link #effects}, so catalogues of
     * the built-in effects do not list it.
     */
    public static final EffectDesc PLUGIN = new EffectDesc(PLUGIN_TYPE, "Plugin", "Plugin", "#7c5cff",
            "A VST3 plugin installed on this PC, running inside the rig", List.of());

    public Optional<EffectDesc> effect(String type) {
        if (PLUGIN_TYPE.equals(type)) return Optional.of(PLUGIN);
        return effects.stream().filter(e -> e.type().equals(type)).findFirst();
    }

    public static EngineDescription parse(String json) { return Json.read(json, EngineDescription.class); }

    /**
     * The description bundled with the application (generated from the native engine at build time by
     * {@code bybobylab_tests --describe}). Used when the native library is unavailable and in unit tests.
     */
    public static EngineDescription bundled() {
        try (InputStream in = EngineDescription.class.getResourceAsStream("/engine/description.json")) {
            if (in == null) throw new IllegalStateException("engine/description.json is missing from the application resources");
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
