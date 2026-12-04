package com.bybobylab.presets;

import com.bybobylab.guitar.model.RigModel;
import java.util.List;
import java.util.Objects;

/**
 * A stored guitar tone: a complete rig plus the information the preset browser shows for it.
 *
 * <p>Built-in presets ship with the application and are read-only (ids start with {@link #BUILT_IN_PREFIX});
 * user presets live in the database. The record is immutable: {@link #rig()} hands out a private copy.
 *
 * @param id          stable identity ("builtin:clean-studio" or a UUID for user presets)
 * @param name        display name, unique among all presets (case-insensitive)
 * @param category    tonal family used by the browser filter ("Clean", "Metal", ...), may be empty
 * @param description free text, may be empty
 * @param tags        search keywords
 * @param builtIn     true for presets that ship with Byboby-lab
 * @param favourite   marked by the user (works for built-in presets too)
 * @param rig         the processing configuration
 * @param modifiedAt  milliseconds since the epoch of the last change (0 for built-in presets)
 */
public record Preset(String id, String name, String category, String description, List<String> tags, boolean builtIn, boolean favourite,
                     RigModel rig, long modifiedAt) {
    public static final String BUILT_IN_PREFIX = "builtin:";

    public Preset {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(rig, "rig");
        name = name == null ? "" : name.trim();
        category = category == null ? "" : category.trim();
        description = description == null ? "" : description.trim();
        tags = tags == null ? List.of() : List.copyOf(tags);
        rig = rig.copy();
    }

    /** A private copy of the rig; changing it does not change the preset. */
    @Override
    public RigModel rig() { return rig.copy(); }

    Preset withFavourite(boolean value) { return new Preset(id, name, category, description, tags, builtIn, value, rig, modifiedAt); }
}
