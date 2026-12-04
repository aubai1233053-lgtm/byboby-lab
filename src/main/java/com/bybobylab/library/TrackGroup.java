package com.bybobylab.library;

import java.util.List;

/**
 * Tracks grouped under one name - an artist or a genre.
 *
 * @param name         display name ("Unknown Artist" / "Unknown Genre" for untagged tracks)
 * @param albumCount   number of distinct albums among the tracks
 * @param totalSeconds sum of the track durations
 * @param artworkKey   cover image key of the first track that has one, "" otherwise
 * @param tracks       the tracks, ordered by album, track number and title
 */
public record TrackGroup(String name, int albumCount, double totalSeconds, String artworkKey, List<Track> tracks) {
    public TrackGroup {
        tracks = List.copyOf(tracks);
    }

    public int trackCount() { return tracks.size(); }
}
