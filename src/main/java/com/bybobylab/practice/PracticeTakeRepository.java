package com.bybobylab.practice;

import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Practice recording history (metadata only - the audio stays in WAV files). */
public final class PracticeTakeRepository {
    public static final List<Migration> MIGRATIONS = List.of(new Migration("practice", 1, "practice takes",
            "CREATE TABLE practice_takes (id INTEGER PRIMARY KEY AUTOINCREMENT, created_at INTEGER NOT NULL, backing_title TEXT NOT NULL DEFAULT '', "
                    + "backing_path TEXT, backing_position REAL NOT NULL DEFAULT 0, speed REAL NOT NULL DEFAULT 1, seconds REAL NOT NULL DEFAULT 0, "
                    + "processed_path TEXT, di_path TEXT, rig_name TEXT NOT NULL DEFAULT '', latency_seconds REAL NOT NULL DEFAULT 0, note TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX idx_practice_takes_created ON practice_takes (created_at DESC)"));

    private final Database db;

    public PracticeTakeRepository(Database db) { this.db = db; }

    /** Stores a take (its {@code id} is ignored) and returns it with the assigned id. */
    public PracticeTake insert(PracticeTake t) {
        long id = db.writeReturning(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO practice_takes (created_at, backing_title, backing_path, backing_position, speed, seconds, "
                    + "processed_path, di_path, rig_name, latency_seconds, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, t.createdAt());
                ps.setString(2, nz(t.backingTitle()));
                ps.setString(3, text(t.backingPath()));
                ps.setDouble(4, t.backingPosition());
                ps.setDouble(5, t.speed());
                ps.setDouble(6, t.seconds());
                ps.setString(7, text(t.processedPath()));
                ps.setString(8, text(t.diPath()));
                ps.setString(9, nz(t.rigName()));
                ps.setDouble(10, t.latencySeconds());
                ps.setString(11, nz(t.note()));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    return keys.getLong(1);
                }
            }
        });
        return new PracticeTake(id, t.createdAt(), nz(t.backingTitle()), t.backingPath(), t.backingPosition(), t.speed(), t.seconds(), t.processedPath(), t.diPath(),
                nz(t.rigName()), t.latencySeconds(), nz(t.note()));
    }

    /** Newest first. */
    public List<PracticeTake> all() {
        return db.read(c -> {
            List<PracticeTake> list = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT * FROM practice_takes ORDER BY created_at DESC, id DESC")) {
                while (rs.next()) list.add(map(rs));
            }
            return list;
        });
    }

    public Optional<PracticeTake> find(long id) {
        return db.read(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM practice_takes WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.empty();
                }
            }
        });
    }

    public void updateNote(long id, String note) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE practice_takes SET note = ? WHERE id = ?")) {
                ps.setString(1, nz(note));
                ps.setLong(2, id);
                ps.executeUpdate();
            }
        });
    }

    public void delete(long id) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM practice_takes WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        });
    }

    private static PracticeTake map(ResultSet rs) throws SQLException {
        return new PracticeTake(rs.getLong("id"), rs.getLong("created_at"), rs.getString("backing_title"), path(rs.getString("backing_path")),
                rs.getDouble("backing_position"), rs.getDouble("speed"), rs.getDouble("seconds"), path(rs.getString("processed_path")), path(rs.getString("di_path")),
                rs.getString("rig_name"), rs.getDouble("latency_seconds"), rs.getString("note"));
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String text(Path p) { return p == null ? null : p.toString(); }

    private static Path path(String s) { return s == null || s.isEmpty() ? null : Path.of(s); }
}
