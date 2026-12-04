package com.bybobylab.playback;

import com.bybobylab.database.Database;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The play history (one row per recorded play) and the listening statistics derived from it. A play is
 * recorded by {@link PlaybackService} once a track has been listened to for 30 seconds or half its length;
 * the listened time of that row keeps growing until the track ends or is left.
 */
public final class HistoryService {
    private final Database db;
    private final LibraryService library;

    public HistoryService(Database db, LibraryService library) {
        this.db = db;
        this.library = library;
    }

    /**
     * Stores a play and updates the track's play count in the library.
     *
     * @return the id of the history row, for {@link #updateListened}
     */
    public long recordPlay(long trackId, long playedAtMillis, double listenedSeconds) {
        long id = db.writeReturning(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO play_history (track_id, played_at, seconds) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, trackId);
                ps.setLong(2, playedAtMillis);
                ps.setDouble(3, Math.max(0, listenedSeconds));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    return keys.getLong(1);
                }
            }
        });
        library.playRecorded(trackId);
        return id;
    }

    /** Sets the final listening time of a recorded play. */
    public void updateListened(long historyId, double listenedSeconds) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE play_history SET seconds = ? WHERE id = ?")) {
                ps.setDouble(1, Math.max(0, listenedSeconds));
                ps.setLong(2, historyId);
                ps.executeUpdate();
            }
        });
    }

    /** Statistics for the last {@code days} days (0 = all time) in the system time zone. Blocking database query. */
    public ListeningStats statistics(int days) { return statistics(days, 10, ZoneId.systemDefault(), System.currentTimeMillis()); }

    /**
     * Computes the statistics.
     *
     * @param days     length of the period ending today; 0 = everything ever recorded (the per-day series then
     *                 covers the last 30 days)
     * @param topCount length of each ranking
     * @param zone     time zone that defines calendar days
     * @param nowMillis the current time (a parameter so that tests are deterministic)
     */
    public ListeningStats statistics(int days, int topCount, ZoneId zone, long nowMillis) {
        LocalDate today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate();
        int chartDays = days > 0 ? days : 30;
        LocalDate chartStart = today.minusDays(chartDays - 1L);
        long since = days > 0 ? chartStart.atStartOfDay(zone).toInstant().toEpochMilli() : Long.MIN_VALUE;

        record Row(long trackId, long playedAt, double seconds) {}
        List<Row> rows = db.read(c -> {
            List<Row> list = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT track_id, played_at, seconds FROM play_history WHERE played_at >= ? AND played_at <= ?")) {
                ps.setLong(1, since);
                ps.setLong(2, nowMillis);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(new Row(rs.getLong(1), rs.getLong(2), rs.getDouble(3)));
                }
            }
            return list;
        });

        final class Tally {
            final String name, detail;
            final long trackId;
            int plays;
            double seconds;

            Tally(String name, String detail, long trackId) {
                this.name = name;
                this.detail = detail;
                this.trackId = trackId;
            }

            ListeningStats.Ranked ranked() { return new ListeningStats.Ranked(name, detail, plays, seconds, trackId); }
        }
        Map<Long, Tally> byTrack = new LinkedHashMap<>();
        Map<String, Tally> byArtist = new LinkedHashMap<>(), byAlbum = new LinkedHashMap<>();
        Map<LocalDate, double[]> byDay = new LinkedHashMap<>();
        for (int i = 0; i < chartDays; i++) byDay.put(chartStart.plusDays(i), new double[2]);
        Set<Long> distinctTracks = new HashSet<>();
        double totalSeconds = 0;
        for (Row row : rows) {
            Track t = library.track(row.trackId()).orElse(null);
            if (t == null) continue;
            totalSeconds += row.seconds();
            distinctTracks.add(t.id());
            Tally track = byTrack.computeIfAbsent(t.id(), k -> new Tally(t.title(), t.displayArtist(), t.id()));
            Tally artist = byArtist.computeIfAbsent(t.displayArtist().toLowerCase(Locale.ROOT), k -> new Tally(t.displayArtist(), "", t.id()));
            Tally album = byAlbum.computeIfAbsent(t.albumArtistOrArtist().toLowerCase(Locale.ROOT) + '\u0000' + t.displayAlbum().toLowerCase(Locale.ROOT),
                    k -> new Tally(t.displayAlbum(), t.albumArtistOrArtist(), t.id()));
            for (Tally tally : List.of(track, artist, album)) {
                tally.plays++;
                tally.seconds += row.seconds();
            }
            double[] day = byDay.get(Instant.ofEpochMilli(row.playedAt()).atZone(zone).toLocalDate());
            if (day != null) {
                day[0]++;
                day[1] += row.seconds();
            }
        }
        Comparator<Tally> best = Comparator.comparingInt((Tally t) -> t.plays).thenComparingDouble(t -> t.seconds).reversed()
                .thenComparing(t -> t.name, String.CASE_INSENSITIVE_ORDER);
        List<ListeningStats.Day> series = new ArrayList<>(chartDays);
        byDay.forEach((date, v) -> series.add(new ListeningStats.Day(date, (int) v[0], v[1])));
        int plays = byTrack.values().stream().mapToInt(t -> t.plays).sum();
        return new ListeningStats(plays, totalSeconds, distinctTracks.size(), byArtist.size(),
                byTrack.values().stream().sorted(best).limit(topCount).map(Tally::ranked).toList(),
                byArtist.values().stream().sorted(best).limit(topCount).map(Tally::ranked).toList(),
                byAlbum.values().stream().sorted(best).limit(topCount).map(Tally::ranked).toList(), series);
    }
}
