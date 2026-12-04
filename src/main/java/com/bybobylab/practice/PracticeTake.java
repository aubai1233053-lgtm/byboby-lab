package com.bybobylab.practice;

import java.nio.file.Path;

/**
 * One recorded practice performance: the guitar (processed, and optionally the dry DI) captured while a
 * backing track played. The backing track itself is never part of the files - it is referenced, together
 * with the position it was at when the recording began, so that the take can be replayed in sync.
 *
 * @param id              database id
 * @param createdAt       epoch milliseconds
 * @param backingTitle    display text of the backing track ("Artist - Title"), may be empty
 * @param backingPath     backing track file, null when the take was recorded without one
 * @param backingPosition position of the backing track (seconds) when the first sample was captured
 * @param speed           playback speed of the backing track during the take (1.0 = original)
 * @param seconds         length of the take
 * @param processedPath   the guitar as heard through the rig (stereo WAV)
 * @param diPath          the dry guitar (mono WAV), null when DI recording was off
 * @param rigName         name of the guitar preset in use
 * @param latencySeconds  round-trip latency to skip at the start of the files when aligning with the backing
 * @param note            free text
 */
public record PracticeTake(long id, long createdAt, String backingTitle, Path backingPath, double backingPosition, double speed, double seconds,
                           Path processedPath, Path diPath, String rigName, double latencySeconds, String note) {

    public PracticeTake withNote(String newNote) {
        return new PracticeTake(id, createdAt, backingTitle, backingPath, backingPosition, speed, seconds, processedPath, diPath, rigName, latencySeconds, newNote);
    }

    /** The file to listen to: the processed guitar when it exists, otherwise the DI. */
    public Path audiblePath() { return processedPath != null ? processedPath : diPath; }
}
