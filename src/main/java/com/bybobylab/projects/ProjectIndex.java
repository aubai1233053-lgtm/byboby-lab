package com.bybobylab.projects;

import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/**
 * The SQLite index of known projects and when they were last opened. It only stores paths and a little
 * metadata for the browser - the projects themselves live in their folders, and a row whose folder has
 * disappeared is simply reported as unavailable.
 */
public final class ProjectIndex {
    public static final List<Migration> MIGRATIONS = List.of(new Migration("projects", 1, "project index",
            "CREATE TABLE projects (path TEXT PRIMARY KEY, name TEXT NOT NULL, last_opened INTEGER NOT NULL DEFAULT 0, "
                    + "modified INTEGER NOT NULL DEFAULT 0, length_seconds REAL NOT NULL DEFAULT 0, track_count INTEGER NOT NULL DEFAULT 0, "
                    + "added INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX projects_last_opened ON projects (last_opened DESC)"));

    /** A stored row (availability is decided by the caller, who looks at the disk). */
    public record Row(Path folder, String name, long lastOpened, long modified, double lengthSeconds, int trackCount) {}

    private final Database db;

    public ProjectIndex(Database db) { this.db = db; }

    static String key(Path folder) { return folder.toAbsolutePath().normalize().toString(); }

    /** Adds a project or refreshes its metadata; the last-opened time of an existing row is kept. */
    public void upsert(Path folder, String name, long modified, double lengthSeconds, int trackCount) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO projects (path, name, modified, length_seconds, track_count, added) VALUES (?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT(path) DO UPDATE SET name = excluded.name, modified = excluded.modified, length_seconds = excluded.length_seconds, "
                    + "track_count = excluded.track_count")) {
                ps.setString(1, key(folder));
                ps.setString(2, name);
                ps.setLong(3, modified);
                ps.setDouble(4, lengthSeconds);
                ps.setInt(5, trackCount);
                ps.setLong(6, System.currentTimeMillis());
                ps.executeUpdate();
            }
        });
    }

    public void touchOpened(Path folder, long when) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE projects SET last_opened = ? WHERE path = ?")) {
                ps.setLong(1, when);
                ps.setString(2, key(folder));
                ps.executeUpdate();
            }
        });
    }

    public void remove(Path folder) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM projects WHERE path = ?")) {
                ps.setString(1, key(folder));
                ps.executeUpdate();
            }
        });
    }

    /** Re-keys a row after its folder was renamed, keeping its history. */
    public void move(Path from, Path to, String newName) {
        db.write(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM projects WHERE path = ?")) {
                del.setString(1, key(to));
                del.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE projects SET path = ?, name = ? WHERE path = ?")) {
                ps.setString(1, key(to));
                ps.setString(2, newName);
                ps.setString(3, key(from));
                ps.executeUpdate();
            }
        });
    }

    public boolean contains(Path folder) {
        return db.read(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM projects WHERE path = ?")) {
                ps.setString(1, key(folder));
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    /** Every row, most recently opened first. */
    public List<Row> all() {
        return db.read(c -> {
            List<Row> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT path, name, last_opened, modified, length_seconds, track_count FROM projects ORDER BY last_opened DESC, modified DESC, name");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(new Row(Path.of(rs.getString(1)), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getDouble(5), rs.getInt(6)));
            }
            return rows;
        });
    }
}
