package com.bybobylab.library;

import java.util.List;

/**
 * An album as derived from the tags of the library's tracks: all tracks sharing an album title and album
 * artist (or track artist when no album artist is tagged).
 *
 * @param title        album title for display ("Unknown Album" for tracks without one)
 * @param artist       album artist for display
 * @param year         most recent year among the tracks, 0 when unknown
 * @param totalSeconds sum of the track durations
 * @param artworkKey   cover image key of the first track that has one, "" otherwise
 * @param tracks       the tracks in album order (track number, then title)
 */
public record Album(String title, String artist, int year, double totalSeconds, String artworkKey, List<Track> tracks) {
    public Album {
        tracks = List.copyOf(tracks);
    }

    public int trackCount() { return tracks.size(); }
}
