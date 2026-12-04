package com.bybobylab.playback;

import com.bybobylab.database.Database;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Persists the play queue (track ids in play order), the current entry and the playback position. */
public final class QueueStore {

    /** A stored queue. {@code currentIndex} is -1 when no entry was current. */
    public record Saved(List<Long> trackIds, int currentIndex, double positionSeconds) {
        public Saved {
            trackIds = List.copyOf(trackIds);
        }
    }

    private final Database db;

    public QueueStore(Database db) { this.db = db; }

    /** Replaces the stored queue. */
    public void save(List<Long> trackIds, int currentIndex, double positionSeconds) {
        db.write(c -> {
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM play_queue");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO play_queue (position, track_id) VALUES (?, ?)")) {
                for (int i = 0; i < trackIds.size(); i++) {
                    ps.setInt(1, i);
                    ps.setLong(2, trackIds.get(i));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            writeState(c, currentIndex, positionSeconds);
        });
    }

    /** Updates only the current entry and position (cheap; called every few seconds during playback). */
    public void savePosition(int currentIndex, double positionSeconds) { db.write(c -> writeState(c, currentIndex, positionSeconds)); }

    private static void writeState(java.sql.Connection c, int currentIndex, double positionSeconds) throws java.sql.SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO play_queue_state (id, current_index, position_seconds) VALUES (1, ?, ?) "
                + "ON CONFLICT(id) DO UPDATE SET current_index = excluded.current_index, position_seconds = excluded.position_seconds")) {
            ps.setInt(1, currentIndex);
            ps.setDouble(2, Math.max(0, positionSeconds));
            ps.executeUpdate();
        }
    }

    /**
     * Loads the stored queue. Tracks removed from the library since it was saved are gone from it (the table
     * cascades); the current index is adjusted accordingly, and falls back to the first entry at position 0
     * when the current track itself was removed.
     */
    public Saved load() {
        return db.read(c -> {
            List<Long> ids = new ArrayList<>();
            List<Integer> positions = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT position, track_id FROM play_queue ORDER BY position")) {
                while (rs.next()) {
                    positions.add(rs.getInt(1));
                    ids.add(rs.getLong(2));
                }
            }
            int savedIndex = -1;
            double seconds = 0;
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT current_index, position_seconds FROM play_queue_state WHERE id = 1")) {
                if (rs.next()) {
                    savedIndex = rs.getInt(1);
                    seconds = rs.getDouble(2);
                }
            }
            // the saved index refers to the original positions; rows may have been removed by cascading deletes
            int current = positions.indexOf(savedIndex);
            if (current < 0) seconds = 0;
            if (current < 0 && !ids.isEmpty() && savedIndex >= 0) current = 0;
            return new Saved(ids, current, seconds);
        });
    }
}
