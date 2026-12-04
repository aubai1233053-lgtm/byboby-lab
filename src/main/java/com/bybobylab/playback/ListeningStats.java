package com.bybobylab.playback;

import java.time.LocalDate;
import java.util.List;

/**
 * Listening statistics over a period, computed from the play history.
 *
 * @param plays       number of recorded plays
 * @param seconds     total listening time
 * @param tracks      number of different tracks played
 * @param artists     number of different artists played
 * @param topTracks   most played tracks, best first
 * @param topArtists  most played artists
 * @param topAlbums   most played albums
 * @param days        one entry per calendar day of the period, oldest first, including days without plays
 */
public record ListeningStats(int plays, double seconds, int tracks, int artists, List<Ranked> topTracks, List<Ranked> topArtists,
                             List<Ranked> topAlbums, List<Day> days) {

    /**
     * One row of a ranking.
     *
     * @param name    track title, artist name or album title
     * @param detail  secondary text (the track's or album's artist), "" for artists
     * @param plays   recorded plays in the period
     * @param seconds listening time in the period
     * @param trackId the track for a track ranking, otherwise a representative track (for artwork); -1 when unknown
     */
    public record Ranked(String name, String detail, int plays, double seconds, long trackId) {}

    /** Plays and listening time of one calendar day. */
    public record Day(LocalDate date, int plays, double seconds) {}

    public ListeningStats {
        topTracks = List.copyOf(topTracks);
        topArtists = List.copyOf(topArtists);
        topAlbums = List.copyOf(topAlbums);
        days = List.copyOf(days);
    }

    public boolean isEmpty() { return plays == 0; }
}
