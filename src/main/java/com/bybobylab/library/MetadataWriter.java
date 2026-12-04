package com.bybobylab.library;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;

/** Writes edited tags back into audio files with jaudiotagger. */
public final class MetadataWriter {

    /**
     * Outcome of writing tags to a file.
     *
     * @param written true when the file now carries the new tags
     * @param problem why nothing (or not everything) was written; "" when all went well
     */
    public record Result(boolean written, String problem) {
        public boolean complete() { return written && problem.isEmpty(); }
    }

    static {
        TaggerSetup.ensure();
    }

    private MetadataWriter() {}

    /**
     * Stores {@code tags} in {@code file}. Never throws: a file that is missing, read-only, in use, damaged or of
     * a format without tag support (raw AAC) yields a result with {@code written == false} and the reason.
     */
    public static Result write(Path file, TrackTags tags) {
        if (!Files.isRegularFile(file)) return new Result(false, "the file no longer exists");
        if (!Files.isWritable(file)) return new Result(false, "the file is read-only");
        String extension = FileNameParser.extension(file);
        if (extension.equals("aac")) return new Result(false, "raw AAC files cannot store tags");
        try {
            AudioFile audio = AudioFileIO.read(file.toFile());
            Tag tag = audio.getTagOrCreateAndSetDefault();
            List<String> skipped = new ArrayList<>();
            set(tag, FieldKey.TITLE, tags.title(), "title", skipped);
            set(tag, FieldKey.ARTIST, tags.artist(), "artist", skipped);
            set(tag, FieldKey.ALBUM, tags.album(), "album", skipped);
            set(tag, FieldKey.ALBUM_ARTIST, tags.albumArtist(), "album artist", skipped);
            set(tag, FieldKey.GENRE, tags.genre(), "genre", skipped);
            set(tag, FieldKey.TRACK, tags.trackNumber() > 0 ? Integer.toString(tags.trackNumber()) : "", "track number", skipped);
            set(tag, FieldKey.YEAR, tags.year() > 0 ? Integer.toString(tags.year()) : "", "year", skipped);
            audio.commit();
            if (skipped.isEmpty()) return new Result(true, "");
            return new Result(true, extension.toUpperCase(Locale.ROOT) + " files cannot store: " + String.join(", ", skipped));
        } catch (Exception | LinkageError e) {
            String message = e.getMessage();
            return new Result(false, message == null || message.isBlank() ? e.getClass().getSimpleName() : message);
        }
    }

    private static void set(Tag tag, FieldKey key, String value, String label, List<String> skipped) {
        try {
            if (value.isEmpty()) tag.deleteField(key);
            else tag.setField(key, value);
        } catch (Exception unsupported) {
            if (!value.isEmpty()) skipped.add(label);
        }
    }
}
