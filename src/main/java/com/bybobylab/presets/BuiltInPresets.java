package com.bybobylab.presets;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The presets that ship with Byboby-lab. Each one is a {@code .bybobylabpreset} file under {@code /presets} in the
 * application resources (the same format users export), listed in {@code /presets/builtin.index}; an
 * additional {@code "id"} field gives the stable identity. Built-in presets are read-only.
 */
public final class BuiltInPresets {
    private static final Logger LOG = Logger.getLogger(BuiltInPresets.class.getName());
    private static final String FOLDER = "/presets/";
    private static final String INDEX = FOLDER + "builtin.index";

    private BuiltInPresets() {}

    /** Result of loading the bundled presets: the presets, and any repairs a resource needed (none are expected). */
    public record Loaded(List<Preset> presets, List<String> problems) {}

    /** Loads every bundled preset for the given engine. Never fails: a broken resource is skipped and reported. */
    public static Loaded load(EngineDescription description) {
        List<Preset> presets = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (String file : index()) {
            try {
                String text = resource(FOLDER + file);
                PresetFile.Parsed parsed = PresetFile.decode(text, file, description);
                String slug = Json.parse(text).path("id").asText("").trim();
                if (slug.isEmpty()) slug = file.replace(PresetFile.EXTENSION, "");
                String id = Preset.BUILT_IN_PREFIX + slug;
                if (!ids.add(id)) {
                    problems.add(file + ": duplicate id " + id);
                    continue;
                }
                for (String repair : parsed.repairs()) problems.add(file + ": " + repair);
                RigModel rig = parsed.content().rig();
                for (int i = 0; i < rig.pedals.size(); i++) rig.pedals.get(i).id = slug + "-" + (i + 1);  // stable pedal ids
                PresetFile.Content c = parsed.content();
                presets.add(new Preset(id, c.name(), c.category(), c.description(), c.tags(), true, false, rig, 0L));
            } catch (RuntimeException e) {
                problems.add(file + ": " + e.getMessage());
            }
        }
        if (!problems.isEmpty()) LOG.warning("Built-in preset problems: " + problems);
        return new Loaded(List.copyOf(presets), List.copyOf(problems));
    }

    /** File names of the bundled presets, in display order. */
    static List<String> index() {
        List<String> files = new ArrayList<>();
        for (String line : resource(INDEX).split("\\R")) {
            String name = line.trim();
            if (!name.isEmpty() && !name.startsWith("#")) files.add(name);
        }
        return files;
    }

    private static String resource(String path) {
        try (InputStream in = BuiltInPresets.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException(path + " is missing from the application resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
