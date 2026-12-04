package com.bybobylab.library;

import com.bybobylab.database.Database;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Playlists: create, rename, delete, and add / remove / reorder their entries. Everything is stored
 * immediately; entry positions are always the contiguous range 0..n-1. Methods are small database
 * operations and may be called from any thread. Changes are announced with
 * {@link LibraryService.LibraryChanged} of kind {@code PLAYLISTS}.
 */
public final class PlaylistService {
    private final Database db;
    private final LibraryService library;

    public PlaylistService(Database db, LibraryService library) {
        this.db = db;
        this.library = library;
    }

    /** All playlists ordered by name. */
    public List<Playlist> playlists() {
        return db.read(c -> {
            List<Playlist> list = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT p.id, p.name, COUNT(pt.id), COALESCE(SUM(t.duration), 0), p.created_at FROM playlists p "
                            + "LEFT JOIN playlist_tracks pt ON pt.playlist_id = p.id LEFT JOIN tracks t ON t.id = pt.track_id "
                            + "GROUP BY p.id ORDER BY p.name COLLATE NOCASE")) {
                while (rs.next()) list.add(new Playlist(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getDouble(4), rs.getLong(5)));
            }
            return list;
        });
    }

    public Optional<Playlist> playlist(long id) { return playlists().stream().filter(p -> p.id() == id).findFirst(); }

    public Optional<Playlist> findByName(String name) {
        String wanted = name == null ? "" : name.strip();
        return playlists().stream().filter(p -> p.name().equalsIgnoreCase(wanted)).findFirst();
    }

    /**
     * Creates an empty playlist.
     *
     * @throws IllegalArgumentException when the name is blank or already in use
     */
    public Playlist create(String name) {
        String clean = validName(name, -1);
        long now = System.currentTimeMillis();
        long id = db.writeReturning(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO playlists (name, created_at, updated_at) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, clean);
                ps.setLong(2, now);
                ps.setLong(3, now);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    return keys.getLong(1);
                }
            }
        });
        library.publishPlaylistsChanged();
        return new Playlist(id, clean, 0, 0, now);
    }

    /** @throws IllegalArgumentException when the name is blank or used by another playlist */
    public void rename(long playlistId, String name) {
        String clean = validName(name, playlistId);
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE playlists SET name = ?, updated_at = ? WHERE id = ?")) {
                ps.setString(1, clean);
                ps.setLong(2, System.currentTimeMillis());
                ps.setLong(3, playlistId);
                ps.executeUpdate();
            }
        });
        library.publishPlaylistsChanged();
    }

    public void delete(long playlistId) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM playlists WHERE id = ?")) {
                ps.setLong(1, playlistId);
                ps.executeUpdate();
            }
        });
        library.publishPlaylistsChanged();
    }

    /** The entries of a playlist in order. Entries whose track has left the library do not exist any more. */
    public List<Playlist.Entry> entries(long playlistId) {
        List<long[]> rows = db.read(c -> entryRows(c, playlistId));
        List<Playlist.Entry> entries = new ArrayList<>(rows.size());
        for (long[] row : rows) {
            Optional<Track> track = library.track(row[1]);
            if (track.isPresent()) entries.add(new Playlist.Entry(row[0], entries.size(), track.get()));
        }
        return entries;
    }

    /** The tracks of a playlist in order. */
    public List<Track> tracks(long playlistId) { return entries(playlistId).stream().map(Playlist.Entry::track).toList(); }

    /** Appends tracks to the end of a playlist, in the given order (duplicates are allowed). */
    public void addTracks(long playlistId, List<Long> trackIds) {
        if (trackIds.isEmpty()) return;
        db.write(c -> {
            int position = entryRows(c, playlistId).size();
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO playlist_tracks (playlist_id, track_id, position) VALUES (?, ?, ?)")) {
                for (long trackId : trackIds) {
                    ps.setLong(1, playlistId);
                    ps.setLong(2, trackId);
                    ps.setInt(3, position++);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            touch(c, playlistId);
        });
        library.publishPlaylistsChanged();
    }

    /** Removes the given entries (see {@link Playlist.Entry#entryId()}) and closes the gaps. */
    public void removeEntries(long playlistId, Collection<Long> entryIds) {
        if (entryIds.isEmpty()) return;
        Set<Long> remove = new HashSet<>(entryIds);
        db.write(c -> {
            List<Long> kept = new ArrayList<>();
            for (long[] row : entryRows(c, playlistId)) if (!remove.contains(row[0])) kept.add(row[0]);
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM playlist_tracks WHERE id = ? AND playlist_id = ?")) {
                for (long id : remove) {
                    ps.setLong(1, id);
                    ps.setLong(2, playlistId);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            renumber(c, kept);
            touch(c, playlistId);
        });
        library.publishPlaylistsChanged();
    }

    /**
     * Moves the entry at {@code fromIndex} so that it ends up at {@code toIndex} (both 0-based positions in the
     * current order; out-of-range targets are clamped).
     */
    public void move(long playlistId, int fromIndex, int toIndex) {
        boolean changed = db.writeReturning(c -> {
            List<Long> order = new ArrayList<>();
            for (long[] row : entryRows(c, playlistId)) order.add(row[0]);
            if (fromIndex < 0 || fromIndex >= order.size()) return false;
            int target = Math.max(0, Math.min(order.size() - 1, toIndex));
            if (target == fromIndex) return false;
            order.add(target, order.remove(fromIndex));
            renumber(c, order);
            touch(c, playlistId);
            return true;
        });
        if (changed) library.publishPlaylistsChanged();
    }

    // ------------------------------------------------------------------ helpers
    private String validName(String name, long ownId) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) throw new IllegalArgumentException("A playlist needs a name");
        Optional<Playlist> clash = findByName(clean);
        if (clash.isPresent() && clash.get().id() != ownId) throw new IllegalArgumentException("A playlist named \"" + clash.get().name() + "\" already exists");
        return clean;
    }

    /** (entry id, track id) pairs in playlist order. */
    private static List<long[]> entryRows(Connection c, long playlistId) throws SQLException {
        List<long[]> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, track_id FROM playlist_tracks WHERE playlist_id = ? ORDER BY position, id")) {
            ps.setLong(1, playlistId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(new long[] {rs.getLong(1), rs.getLong(2)});
            }
        }
        return rows;
    }

    private static void renumber(Connection c, List<Long> entryIdsInOrder) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE playlist_tracks SET position = ? WHERE id = ?")) {
            for (int i = 0; i < entryIdsInOrder.size(); i++) {
                ps.setInt(1, i);
                ps.setLong(2, entryIdsInOrder.get(i));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void touch(Connection c, long playlistId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE playlists SET updated_at = ? WHERE id = ?")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setLong(2, playlistId);
            ps.executeUpdate();
        }
    }
}
