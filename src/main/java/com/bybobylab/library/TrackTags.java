package com.bybobylab.library;

/**
 * The descriptive tags of a track that the user can edit. Text values are never null ("" = not set);
 * numbers are 0 when unknown.
 */
public record TrackTags(String title, String artist, String album, String albumArtist, String genre, int trackNumber, int year) {

    public TrackTags {
        title = clean(title);
        artist = clean(artist);
        album = clean(album);
        albumArtist = clean(albumArtist);
        genre = clean(genre);
        trackNumber = Math.max(0, trackNumber);
        year = Math.max(0, year);
    }

    private static String clean(String value) { return value == null ? "" : value.strip(); }

    public TrackTags withTitle(String newTitle) { return new TrackTags(newTitle, artist, album, albumArtist, genre, trackNumber, year); }
}
