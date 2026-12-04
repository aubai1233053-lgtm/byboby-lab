package com.bybobylab.library;

import com.bybobylab.database.Database;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** SQL access to the {@code tracks} and {@code favorites} tables. Stateless; all caching lives in {@link LibraryService}. */
final class TrackStore {
    private static final String SELECT = "SELECT t.id, t.path, t.title, t.artist, t.album, t.genre, t.track_number, t.year, t.duration, "
            + "f.track_id IS NOT NULL AS favorite, t.album_artist, t.artwork, t.added_at, COALESCE(h.plays, 0) AS plays, "
            + "COALESCE(h.last_played, 0) AS last_played, t.missing "
            + "FROM tracks t LEFT JOIN favorites f ON f.track_id = t.id "
            + "LEFT JOIN (SELECT track_id, COUNT(*) AS plays, MAX(played_at) AS last_played FROM play_history GROUP BY track_id) h ON h.track_id = t.id";

    /** What the database knows about a file that is already in the library (to skip unchanged files on re-import). */
    record FileStamp(long id, long size, long modified) {}

    /** Result of {@link #upsert}. */
    record Upserted(long id, boolean inserted) {}

    private final Database db;

    TrackStore(Database db) { this.db = db; }

    static String key(Path path) { return path.toAbsolutePath().normalize().toString(); }

    List<Track> loadAll() {
        return db.read(c -> {
            List<Track> tracks = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(SELECT)) {
                while (rs.next()) tracks.add(map(rs));
            }
            return tracks;
        });
    }

    Optional<Track> load(long id) {
        return db.read(c -> {
            try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE t.id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.<Track>empty();
                }
            }
        });
    }

    /** Size and modification time recorded for every file, keyed by lower-case path. */
    Map<String, FileStamp> fileStamps() {
        return db.read(c -> {
            Map<String, FileStamp> stamps = new HashMap<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT id, path, file_size, file_modified FROM tracks")) {
                while (rs.next()) stamps.put(rs.getString(2).toLowerCase(java.util.Locale.ROOT), new FileStamp(rs.getLong(1), rs.getLong(3), rs.getLong(4)));
            }
            return stamps;
        });
    }

    /** Inserts the file, or updates the row with the same path. Call inside {@link Database#write}. */
    Upserted upsert(Connection c, Path path, TrackTags tags, double duration, String artwork, long size, long modified, long now) throws SQLException {
        String key = key(path);
        long existing = -1;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM tracks WHERE path = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) existing = rs.getLong(1);
            }
        }
        if (existing >= 0) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE tracks SET title = ?, artist = ?, album = ?, album_artist = ?, genre = ?, "
                    + "track_number = ?, year = ?, duration = ?, artwork = ?, file_size = ?, file_modified = ?, missing = 0 WHERE id = ?")) {
                bindTags(ps, tags);
                ps.setDouble(8, duration);
                ps.setString(9, artwork);
                ps.setLong(10, size);
                ps.setLong(11, modified);
                ps.setLong(12, existing);
                ps.executeUpdate();
            }
            return new Upserted(existing, false);
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO tracks (title, artist, album, album_artist, genre, track_number, year, duration, "
                + "artwork, file_size, file_modified, path, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            bindTags(ps, tags);
            ps.setDouble(8, duration);
            ps.setString(9, artwork);
            ps.setLong(10, size);
            ps.setLong(11, modified);
            ps.setString(12, key);
            ps.setLong(13, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return new Upserted(keys.getLong(1), true);
            }
        }
    }

    void updateTags(long id, TrackTags tags, long size, long modified) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE tracks SET title = ?, artist = ?, album = ?, album_artist = ?, genre = ?, "
                    + "track_number = ?, year = ?, file_size = ?, file_modified = ? WHERE id = ?")) {
                bindTags(ps, tags);
                ps.setLong(8, size);
                ps.setLong(9, modified);
                ps.setLong(10, id);
                ps.executeUpdate();
            }
        });
    }

    void delete(Collection<Long> ids) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM tracks WHERE id = ?")) {
                for (long id : ids) {
                    ps.setLong(1, id);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        });
    }

    void setFavorite(long id, boolean favorite, long now) {
        db.write(c -> {
            String sql = favorite ? "INSERT OR IGNORE INTO favorites (track_id, added_at) VALUES (?, ?)" : "DELETE FROM favorites WHERE track_id = ?";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, id);
                if (favorite) ps.setLong(2, now);
                ps.executeUpdate();
            }
        });
    }

    void setMissing(Map<Long, Boolean> changes) {
        if (changes.isEmpty()) return;
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE tracks SET missing = ? WHERE id = ?")) {
                for (Map.Entry<Long, Boolean> e : changes.entrySet()) {
                    ps.setInt(1, e.getValue() ? 1 : 0);
                    ps.setLong(2, e.getKey());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        });
    }

    private static void bindTags(PreparedStatement ps, TrackTags tags) throws SQLException {
        ps.setString(1, tags.title());
        ps.setString(2, tags.artist());
        ps.setString(3, tags.album());
        ps.setString(4, tags.albumArtist());
        ps.setString(5, tags.genre());
        ps.setInt(6, tags.trackNumber());
        ps.setInt(7, tags.year());
    }

    private static Track map(ResultSet rs) throws SQLException {
        return new Track(rs.getLong(1), Path.of(rs.getString(2)), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7),
                rs.getInt(8), rs.getDouble(9), rs.getBoolean(10), rs.getString(11), rs.getString(12), rs.getLong(13), rs.getInt(14), rs.getLong(15),
                rs.getInt(16) != 0);
    }
}
