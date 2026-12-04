package com.bybobylab.presets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The {@code .bybobylabpreset} exchange format: a small versioned JSON envelope around a rig.
 *
 * <pre>
 * {
 *   "format": "bybobylab-preset",
 *   "formatVersion": 1,
 *   "name": "Classic Rock",
 *   "category": "Rock",
 *   "description": "...",
 *   "tags": ["crunch", "rhythm"],
 *   "rig": { ...the persistent form of RigModel... }
 * }
 * </pre>
 *
 * Reading validates the envelope, then normalises the rig against the engine description, so a file
 * written by an older or newer engine, or edited by hand, still loads - every repair is reported.
 */
public final class PresetFile {
    public static final String FORMAT = "bybobylab-preset";
    public static final int FORMAT_VERSION = 1;
    public static final String EXTENSION = ".bybobylabpreset";
    /** Marker and extension of preset files saved while the program was called SONORA; still read. */
    public static final String LEGACY_FORMAT = "sonora-preset", LEGACY_EXTENSION = ".sonorapreset";

    private PresetFile() {}

    /** What a preset file carries. */
    public record Content(String name, String category, String description, List<String> tags, RigModel rig) {
        public Content {
            name = name == null ? "" : name.trim();
            category = category == null ? "" : category.trim();
            description = description == null ? "" : description.trim();
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /** A decoded file: its content (rig already normalised) and what had to be repaired on the way. */
    public record Parsed(Content content, List<String> repairs) {}

    /** The file text for a preset. */
    public static String encode(Content content) {
        ObjectNode root = Json.object();
        root.put("format", FORMAT);
        root.put("formatVersion", FORMAT_VERSION);
        root.put("name", content.name());
        root.put("category", content.category());
        root.put("description", content.description());
        ArrayNode tags = root.putArray("tags");
        content.tags().forEach(tags::add);
        root.set("rig", Json.MAPPER.valueToTree(content.rig()));
        return Json.pretty(root);
    }

    /**
     * Decodes file text.
     *
     * @param fallbackName used when the file carries no name (typically the file name without extension)
     * @throws PresetException when the text is not a preset file this version can read
     */
    public static Parsed decode(String text, String fallbackName, EngineDescription description) {
        JsonNode root = Json.parse(text);
        if (!root.isObject()) throw new PresetException("This is not a Byboby-lab preset file: it does not contain valid JSON.");
        String marker = root.path("format").asText("");
        if (!FORMAT.equals(marker) && !LEGACY_FORMAT.equals(marker)) {
            throw new PresetException("This is not a Byboby-lab preset file: the format marker \"" + FORMAT + "\" is missing.");
        }
        int version = root.path("formatVersion").asInt(0);
        if (version < 1) throw new PresetException("This preset file has no valid format version.");
        if (version > FORMAT_VERSION) {
            throw new PresetException("This preset was written by a newer version of Byboby-lab (preset format " + version
                    + "; this version reads format " + FORMAT_VERSION + ").");
        }
        JsonNode rigNode = root.path("rig");
        if (!rigNode.isObject()) throw new PresetException("This preset file contains no rig.");
        RigModel rig;
        try {
            rig = RigModel.fromJson(rigNode.toString());
        } catch (IllegalArgumentException e) {
            throw new PresetException("The rig in this preset file is damaged: " + e.getMessage(), e);
        }
        List<String> repairs = new ArrayList<>(rig.normalise(description));
        Set<String> ids = new HashSet<>();
        for (RigModel.Pedal p : rig.pedals) {
            if (!ids.add(p.id)) {  // a hand-edited file may repeat an id; every pedal needs its own
                p.id = UUID.randomUUID().toString();
                ids.add(p.id);
            }
        }
        String name = root.path("name").asText("").trim();
        if (name.isEmpty()) {
            name = fallbackName == null || fallbackName.isBlank() ? "Imported preset" : fallbackName.trim();
            repairs.add("The file carries no preset name; \"" + name + "\" is used");
        }
        List<String> tags = new ArrayList<>();
        for (JsonNode t : root.path("tags")) {
            String tag = t.asText("").trim();
            if (!tag.isEmpty() && !tags.contains(tag)) tags.add(tag);
        }
        return new Parsed(new Content(name, root.path("category").asText(""), root.path("description").asText(""), tags, rig), repairs);
    }

    public static void write(Path file, Content content) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, encode(content), StandardCharsets.UTF_8);
    }

    /** Reads and decodes a file; see {@link #decode}. */
    public static Parsed read(Path file, EngineDescription description) throws IOException {
        if (Files.size(file) > 4_000_000L) throw new PresetException("This file is far too large to be a Byboby-lab preset.");
        String fileName = file.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        return decode(Files.readString(file, StandardCharsets.UTF_8), dot > 0 ? fileName.substring(0, dot) : fileName, description);
    }
}
