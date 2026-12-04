package com.bybobylab.presets;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.core.Json;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * SQLite storage of user presets and of the favourite marks (which also apply to built-in presets).
 * Plain persistence: naming rules, built-in protection and normalisation live in {@link PresetService}.
 */
public final class PresetRepository {
    /** Schema of the guitar module. */
    public static final List<Migration> MIGRATIONS = List.of(new Migration("guitar", 1, "user presets and favourites",
            "CREATE TABLE guitar_presets (id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL DEFAULT '', "
                    + "description TEXT NOT NULL DEFAULT '', tags TEXT NOT NULL DEFAULT '[]', rig_json TEXT NOT NULL, "
                    + "created_at INTEGER NOT NULL, modified_at INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX guitar_presets_name ON guitar_presets (name COLLATE NOCASE)",
            "CREATE TABLE guitar_preset_favourites (preset_id TEXT PRIMARY KEY)"));

    /** One stored user preset; {@code rigJson} is the persistent form of the rig. */
    public record Row(String id, String name, String category, String description, List<String> tags, String rigJson, long createdAt,
                      long modifiedAt) {
        public Row {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    private final Database db;

    public PresetRepository(Database db) { this.db = db; }

    public List<Row> findAll() {
        return db.read(c -> {
            List<Row> rows = new ArrayList<>();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, name, category, description, tags, rig_json, created_at, modified_at FROM guitar_presets "
                         + "ORDER BY name COLLATE NOCASE")) {
                while (rs.next()) rows.add(row(rs));
            }
            return rows;
        });
    }

    public Optional<Row> find(String id) {
        return db.read(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, category, description, tags, rig_json, created_at, modified_at FROM guitar_presets WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(row(rs)) : Optional.<Row>empty();
                }
            }
        });
    }

    public void insert(Row row) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO guitar_presets (id, name, category, description, tags, rig_json, created_at, "
                    + "modified_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, row.id());
                ps.setString(2, row.name());
                ps.setString(3, row.category());
                ps.setString(4, row.description());
                ps.setString(5, Json.write(row.tags()));
                ps.setString(6, row.rigJson());
                ps.setLong(7, row.createdAt());
                ps.setLong(8, row.modifiedAt());
                ps.executeUpdate();
            }
        });
    }

    /** Rewrites every column except the id and the creation time. Returns false when the id does not exist. */
    public boolean update(Row row) {
        return db.writeReturning(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE guitar_presets SET name = ?, category = ?, description = ?, tags = ?, rig_json = ?, modified_at = ? WHERE id = ?")) {
                ps.setString(1, row.name());
                ps.setString(2, row.category());
                ps.setString(3, row.description());
                ps.setString(4, Json.write(row.tags()));
                ps.setString(5, row.rigJson());
                ps.setLong(6, row.modifiedAt());
                ps.setString(7, row.id());
                return ps.executeUpdate() > 0;
            }
        });
    }

    /** Deletes a preset and its favourite mark. Returns false when the id does not exist. */
    public boolean delete(String id) {
        return db.writeReturning(c -> {
            try (PreparedStatement fav = c.prepareStatement("DELETE FROM guitar_preset_favourites WHERE preset_id = ?")) {
                fav.setString(1, id);
                fav.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM guitar_presets WHERE id = ?")) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public Set<String> favourites() {
        return db.read(c -> {
            Set<String> ids = new LinkedHashSet<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT preset_id FROM guitar_preset_favourites")) {
                while (rs.next()) ids.add(rs.getString(1));
            }
            return ids;
        });
    }

    public void setFavourite(String presetId, boolean favourite) {
        db.write(c -> {
            String sql = favourite ? "INSERT OR IGNORE INTO guitar_preset_favourites (preset_id) VALUES (?)"
                    : "DELETE FROM guitar_preset_favourites WHERE preset_id = ?";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, presetId);
                ps.executeUpdate();
            }
        });
    }

    private static Row row(ResultSet rs) throws java.sql.SQLException {
        List<String> tags = new ArrayList<>();
        for (JsonNode t : Json.parse(rs.getString(5))) tags.add(t.asText());
        return new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), tags, rs.getString(6), rs.getLong(7), rs.getLong(8));
    }
}
