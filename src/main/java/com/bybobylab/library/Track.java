package com.bybobylab.library;

import java.nio.file.Path;

/**
 * One audio file of the music library, as stored in the database. Immutable: an edit, a favourite toggle or
 * a recorded play produces a new instance (obtain it again from {@link LibraryService#track(long)}).
 *
 * @param id              database id (stable for as long as the file stays in the library)
 * @param path            absolute location of the audio file
 * @param title           track title (never empty - falls back to the file name)
 * @param artist          performing artist, "" when unknown
 * @param album           album title, "" when unknown
 * @param genre           genre, "" when unknown
 * @param trackNumber     position on the album, 0 when unknown
 * @param year            release year, 0 when unknown
 * @param durationSeconds length in seconds, 0 when it could not be determined
 * @param favorite        marked as a favourite
 * @param albumArtist     album artist, "" when not tagged
 * @param artworkKey      file name of the cached cover image in the artwork cache, "" when there is none
 * @param addedAt         when the track was imported (epoch milliseconds)
 * @param playCount       number of recorded plays
 * @param lastPlayedAt    time of the most recent recorded play (epoch milliseconds), 0 when never played
 * @param missing         the file was not found the last time the library was checked
 */
public record Track(long id, Path path, String title, String artist, String album, String genre, int trackNumber, int year,
                    double durationSeconds, boolean favorite, String albumArtist, String artworkKey, long addedAt, int playCount,
                    long lastPlayedAt, boolean missing) {

    public static final String UNKNOWN_ARTIST = "Unknown Artist";
    public static final String UNKNOWN_ALBUM = "Unknown Album";
    public static final String UNKNOWN_GENRE = "Unknown Genre";

    public Track {
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        album = album == null ? "" : album;
        genre = genre == null ? "" : genre;
        albumArtist = albumArtist == null ? "" : albumArtist;
        artworkKey = artworkKey == null ? "" : artworkKey;
    }

    /** Artist for display: the tag, or "Unknown Artist". */
    public String displayArtist() { return artist.isBlank() ? UNKNOWN_ARTIST : artist; }

    /** Album for display: the tag, or "Unknown Album". */
    public String displayAlbum() { return album.isBlank() ? UNKNOWN_ALBUM : album; }

    /** Genre for display: the tag, or "Unknown Genre". */
    public String displayGenre() { return genre.isBlank() ? UNKNOWN_GENRE : genre; }

    /** The artist an album is filed under: the album artist when tagged, otherwise the track artist. */
    public String albumArtistOrArtist() { return albumArtist.isBlank() ? displayArtist() : albumArtist; }

    /** "Artist - Title", or just the title when the artist is unknown. */
    public String displayLine() { return artist.isBlank() ? title : artist + " - " + title; }

    /** The editable tags of this track. */
    public TrackTags tags() { return new TrackTags(title, artist, album, albumArtist, genre, trackNumber, year); }
}
