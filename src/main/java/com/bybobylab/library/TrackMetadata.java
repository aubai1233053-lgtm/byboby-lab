package com.bybobylab.library;

/**
 * What could be read from an audio file.
 *
 * @param tags            descriptive tags (completed from the file name where the file has none)
 * @param durationSeconds length in seconds, 0 when unknown
 * @param artwork         embedded cover image, or null
 * @param artworkMime     MIME type of {@code artwork} ("image/jpeg", "image/png"), "" when unknown
 * @param lyrics          embedded lyrics, "" when there are none
 * @param fromTags        true when the file's own tags were read; false when everything was derived from the file name
 */
public record TrackMetadata(TrackTags tags, double durationSeconds, byte[] artwork, String artworkMime, String lyrics, boolean fromTags) {

    public TrackMetadata {
        artworkMime = artworkMime == null ? "" : artworkMime;
        lyrics = lyrics == null ? "" : lyrics;
    }

    public boolean hasArtwork() { return artwork != null && artwork.length > 0; }
}
