package com.bybobylab.library;

/**
 * A user playlist (without its entries - see {@link PlaylistService#entries(long)}).
 *
 * @param id           database id
 * @param name         unique name (case-insensitive)
 * @param trackCount   number of entries
 * @param totalSeconds sum of the entries' durations
 * @param createdAt    creation time (epoch milliseconds)
 */
public record Playlist(long id, String name, int trackCount, double totalSeconds, long createdAt) {

    /**
     * One position of a playlist. A track may occur several times in a playlist; {@code entryId} tells the
     * occurrences apart.
     */
    public record Entry(long entryId, int position, Track track) {}
}
