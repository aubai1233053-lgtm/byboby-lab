package com.bybobylab.guitar.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.core.Json;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A complete guitar rig: pedals in front of the amplifier, the amplifier, the cabinet, and pedals after it.
 *
 * <p>This is the persistent form (presets, projects, the live rig). Effects, amplifier models, cabinet
 * models and parameters are stored by their stable ids, so a preset keeps working when the engine gains
 * parameters or reorders them. {@link #toEngineJson} translates to the index-based layout the engine
 * expects; {@link #normalise} repairs anything a hand-edited or outdated file may contain.
 *
 * <p>Signal order: pedals with {@code post == false} in list order &rarr; amplifier &rarr; cabinet &rarr;
 * pedals with {@code post == true} in list order.
 */
public final class RigModel {
    public static final int FORMAT_VERSION = 1;

    public int version = FORMAT_VERSION;
    public List<Pedal> pedals = new ArrayList<>();
    public Amp amp = new Amp();
    public Cabinet cab = new Cabinet();

    public static final class Pedal {
        /** Identity of this pedal instance within the rig (stable across reordering). */
        public String id = UUID.randomUUID().toString();
        /** Effect type id, e.g. "overdrive". */
        public String type = "";
        public boolean enabled = true;
        /** True when the pedal sits after the amplifier and cabinet (delay, reverb, ...). */
        public boolean post;
        /** Parameter values by parameter id. */
        public Map<String, Float> params = new LinkedHashMap<>();
        /** For a pedal of type {@link EngineDescription#PLUGIN_TYPE}: which plugin, and its settings. Null otherwise. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public PluginRef plugin;

        public Pedal copy() {
            Pedal p = new Pedal();
            p.id = id;
            p.type = type;
            p.enabled = enabled;
            p.post = post;
            p.params = new LinkedHashMap<>(params);
            p.plugin = plugin == null ? null : plugin.copy();
            return p;
        }

        public boolean hostsPlugin() { return EngineDescription.PLUGIN_TYPE.equals(type); }

        /** The name to show: the plugin's own name for a plugin pedal, otherwise the effect's name. */
        public String displayName(EngineDescription d) {
            if (hostsPlugin() && plugin != null && !plugin.name.isBlank()) return plugin.name;
            return d.effect(type == null ? "" : type).map(EffectDesc::name).orElse(type);
        }
    }

    /**
     * A VST3 plugin in a pedal: the module file and the effect class in it (what to load), the name and
     * vendor it reported (what to show, also when the file is missing), and its complete settings as the
     * plugin wrote them (base64, "" for its defaults).
     */
    public static final class PluginRef {
        public String path = "";
        public String classId = "";
        public String name = "";
        public String vendor = "";
        public String state = "";

        public PluginRef copy() {
            PluginRef r = new PluginRef();
            r.path = path;
            r.classId = classId;
            r.name = name;
            r.vendor = vendor;
            r.state = state;
            return r;
        }

        /** Same plugin (file and class), whatever its settings. */
        public boolean samePlugin(PluginRef other) {
            return other != null && path.equalsIgnoreCase(other.path) && classId.equals(other.classId);
        }
    }

    public static final class Amp {
        public boolean enabled = true;
        /** Amplifier model id, e.g. "classicrock". */
        public String model = "clean";
        public Map<String, Float> params = new LinkedHashMap<>();

        public Amp copy() {
            Amp a = new Amp();
            a.enabled = enabled;
            a.model = model;
            a.params = new LinkedHashMap<>(params);
            return a;
        }
    }

    public static final class Cabinet {
        public boolean enabled = true;
        /** Built-in cabinet model id, e.g. "4x12-british". Ignored while {@link #irPath} is set. */
        public String model = "1x12-open";
        /** Path of a user impulse response file, or "" to use the built-in model. */
        public String irPath = "";
        /** 0 = cone centre (bright) .. 1 = cone edge (dark). Built-in models only. */
        public float micPosition = 0.3f;
        /** 0 = on the grille .. 1 = about 30 cm back. Built-in models only. */
        public float micDistance = 0.2f;
        /** "Dynamic", "Condenser" or "Ribbon". Built-in models only. */
        public String micType = "Dynamic";
        /** Output level in dB (-24 .. +12). */
        public float levelDb = 0f;

        public Cabinet copy() {
            Cabinet c = new Cabinet();
            c.enabled = enabled;
            c.model = model;
            c.irPath = irPath;
            c.micPosition = micPosition;
            c.micDistance = micDistance;
            c.micType = micType;
            c.levelDb = levelDb;
            return c;
        }
    }

    // ------------------------------------------------------------------ construction
    /** A clean starting point: no pedals, the clean amplifier, a 1x12 cabinet. */
    public static RigModel defaultRig(EngineDescription d) {
        RigModel rig = new RigModel();
        rig.normalise(d);
        return rig;
    }

    /** A new pedal of the given type with every parameter at its default; time effects default to post-amp. */
    public static Pedal newPedal(EngineDescription d, String type) {
        EffectDesc desc = d.effect(type).orElseThrow(() -> new IllegalArgumentException("Unknown effect type: " + type));
        Pedal p = new Pedal();
        p.type = type;
        p.post = "Time".equals(desc.category());
        for (ParamDesc param : desc.params()) p.params.put(param.id(), param.def());
        return p;
    }

    /** A new plugin pedal with the plugin's default settings; it sits in front of the amplifier. */
    public static Pedal newPluginPedal(PluginRef plugin) {
        Pedal p = new Pedal();
        p.type = EngineDescription.PLUGIN_TYPE;
        p.plugin = plugin.copy();
        return p;
    }

    public RigModel copy() {
        RigModel r = new RigModel();
        r.version = version;
        for (Pedal p : pedals) r.pedals.add(p.copy());
        r.amp = amp.copy();
        r.cab = cab.copy();
        return r;
    }

    // ------------------------------------------------------------------ persistence
    public String toJson() { return Json.write(this); }

    public String toPrettyJson() { return Json.pretty(this); }

    /** Parses the persistent form. Call {@link #normalise} afterwards. */
    public static RigModel fromJson(String json) {
        RigModel rig = Json.read(json, RigModel.class);
        if (rig.pedals == null) rig.pedals = new ArrayList<>();
        if (rig.amp == null) rig.amp = new Amp();
        if (rig.cab == null) rig.cab = new Cabinet();
        return rig;
    }

    /**
     * Makes the rig valid for the given engine: removes pedals of unknown types, fills in missing
     * parameters with their defaults, drops unknown parameters, clamps every value to its range and
     * replaces unknown amplifier / cabinet / microphone ids. Returns a description of each repair.
     */
    public List<String> normalise(EngineDescription d) {
        List<String> repairs = new ArrayList<>();
        if (pedals == null) pedals = new ArrayList<>();
        if (amp == null) amp = new Amp();
        if (cab == null) cab = new Cabinet();
        for (Iterator<Pedal> it = pedals.iterator(); it.hasNext();) {
            Pedal p = it.next();
            EffectDesc desc = p == null ? null : d.effect(p.type == null ? "" : p.type).orElse(null);
            if (desc == null) {
                repairs.add("Removed a pedal of unknown type '" + (p == null ? "null" : p.type) + "'");
                it.remove();
                continue;
            }
            if (p.hostsPlugin()) {
                if (p.plugin == null || p.plugin.path == null || p.plugin.path.isBlank()) {
                    repairs.add("Removed a plugin pedal that does not say which plugin it is");
                    it.remove();
                    continue;
                }
                p.plugin = repaired(p.plugin);  // no null fields
            } else {
                p.plugin = null;
            }
            if (p.id == null || p.id.isBlank()) p.id = UUID.randomUUID().toString();
            p.params = normaliseParams(p.params, desc.params(), desc.name(), repairs);
        }
        while (pedals.size() > d.maxSlots()) {
            pedals.remove(pedals.size() - 1);
            repairs.add("Removed a pedal: the engine supports at most " + d.maxSlots());
        }
        if (amp.model == null || d.amp().modelIndex(amp.model) < 0) {
            if (amp.model != null && !amp.model.isEmpty()) repairs.add("Unknown amplifier model '" + amp.model + "' replaced");
            amp.model = d.amp().models().get(0).id();
        }
        amp.params = normaliseParams(amp.params, d.amp().params(), "Amplifier", repairs);
        if (cab.model == null || d.cabinet().modelIndex(cab.model) < 0) {
            if (cab.model != null && !cab.model.isEmpty()) repairs.add("Unknown cabinet model '" + cab.model + "' replaced");
            cab.model = d.cabinet().models().get(0).id();
        }
        if (cab.irPath == null) cab.irPath = "";
        if (cab.micType == null || !d.cabinet().microphones().contains(cab.micType)) cab.micType = d.cabinet().microphones().get(0);
        cab.micPosition = clamp(cab.micPosition, 0f, 1f, 0.3f);
        cab.micDistance = clamp(cab.micDistance, 0f, 1f, 0.2f);
        cab.levelDb = clamp(cab.levelDb, -24f, 12f, 0f);
        version = FORMAT_VERSION;
        return repairs;
    }

    private static Map<String, Float> normaliseParams(Map<String, Float> values, List<ParamDesc> descs, String owner, List<String> repairs) {
        Map<String, Float> clean = new LinkedHashMap<>();
        for (ParamDesc p : descs) {
            Float v = values == null ? null : values.get(p.id());
            float value = v == null ? p.def() : p.clamp(v);
            if (v != null && (p.isToggle() || p.isChoice())) value = Math.round(value);
            if (v != null && value != v) repairs.add(owner + ": " + p.name() + " adjusted to " + value);
            clean.put(p.id(), value);
        }
        return clean;
    }

    private static PluginRef repaired(PluginRef r) {
        PluginRef c = new PluginRef();
        c.path = r.path;
        c.classId = r.classId == null ? "" : r.classId;
        c.name = r.name == null ? "" : r.name;
        c.vendor = r.vendor == null ? "" : r.vendor;
        c.state = r.state == null ? "" : r.state;
        return c;
    }

    private static float clamp(float v, float min, float max, float fallback) {
        return Float.isNaN(v) ? fallback : Math.max(min, Math.min(max, v));
    }

    // ------------------------------------------------------------------ engine form
    /** The rig in the layout expected by {@code AudioEngine.setRig}. The rig should be normalised first. */
    public String toEngineJson(EngineDescription d) { return toEngineNode(d).toString(); }

    public ObjectNode toEngineNode(EngineDescription d) {
        ObjectNode root = Json.object();
        ArrayNode slots = root.putArray("slots");
        for (Pedal p : enginePedals(d)) {
            EffectDesc desc = d.effect(p.type).orElseThrow();
            ObjectNode slot = slots.addObject();
            slot.put("type", p.type);
            slot.put("enabled", p.enabled);
            slot.put("post", p.post);
            if (p.hostsPlugin()) {
                slot.put("instance", p.id);  // the engine's plugin instance is keyed by the pedal id
                continue;
            }
            ArrayNode params = slot.putArray("params");
            for (ParamDesc param : desc.params()) params.add(value(p.params, param));
        }
        ObjectNode a = root.putObject("amp");
        a.put("enabled", amp.enabled);
        a.put("model", Math.max(0, d.amp().modelIndex(amp.model)));
        ArrayNode ampParams = a.putArray("params");
        for (ParamDesc param : d.amp().params()) ampParams.add(value(amp.params, param));
        root.set("cab", cabinetEngineNode(d));
        return root;
    }

    /** The cabinet alone, in the layout expected by {@code AudioEngine.setCabinet}. */
    public String cabinetEngineJson(EngineDescription d) { return cabinetEngineNode(d).toString(); }

    private ObjectNode cabinetEngineNode(EngineDescription d) {
        ObjectNode c = Json.object();
        c.put("enabled", cab.enabled);
        c.put("model", Math.max(0, d.cabinet().modelIndex(cab.model)));
        c.put("irPath", cab.irPath == null ? "" : cab.irPath);
        c.put("micPosition", cab.micPosition);
        c.put("micDistance", cab.micDistance);
        c.put("micType", Math.max(0, d.cabinet().microphones().indexOf(cab.micType)));
        c.put("levelDb", cab.levelDb);
        return c;
    }

    /**
     * Pedals in the order the engine numbers its slots: exactly the order of {@link #pedals}, skipping
     * unknown types. Engine slot index i therefore refers to {@code enginePedals(d).get(i)}.
     */
    public List<Pedal> enginePedals(EngineDescription d) {
        List<Pedal> list = new ArrayList<>();
        for (Pedal p : pedals) if (p != null && d.effect(p.type == null ? "" : p.type).isPresent()) list.add(p);
        return list;
    }

    /** Engine slot index of a pedal, or -1. */
    public int engineSlotOf(EngineDescription d, String pedalId) {
        List<Pedal> list = enginePedals(d);
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(pedalId)) return i;
        return -1;
    }

    private static float value(Map<String, Float> values, ParamDesc p) {
        Float v = values == null ? null : values.get(p.id());
        return v == null ? p.def() : p.clamp(v);
    }
}
