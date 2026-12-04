package com.bybobylab.library;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.FileProbe;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.audio.AudioHeader;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.images.Artwork;

/**
 * Reads tags, duration, embedded artwork and lyrics from audio files with jaudiotagger. When a file has no
 * tags, or jaudiotagger cannot parse it (raw AAC, unusual containers), the tags are derived from the file
 * name and the duration is asked of the audio engine, which decodes every supported format.
 */
public final class MetadataReader {
    /** File extensions (lower case, without the dot) that can be imported. */
    public static final Set<String> EXTENSIONS = Set.of("mp3", "wav", "flac", "aiff", "aif", "aac", "m4a", "ogg");

    private static final Logger LOG = Logger.getLogger(MetadataReader.class.getName());
    private static final Pattern LEADING_INT = Pattern.compile("^\\s*(\\d{1,9})");
    private static final Pattern YEAR = Pattern.compile("(\\d{4})");

    static {
        TaggerSetup.ensure();
    }

    private final AudioEngine engine;

    /** @param engine used to determine the duration of files jaudiotagger cannot read */
    public MetadataReader(AudioEngine engine) { this.engine = engine; }

    public static boolean isSupported(Path file) { return EXTENSIONS.contains(FileNameParser.extension(file)); }

    /**
     * Reads everything known about {@code file}.
     *
     * @throws IOException when the file does not exist, or neither jaudiotagger nor the audio engine recognises
     *                     it as audio (the message says why)
     */
    public TrackMetadata read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("File not found: " + file);
        if (Files.size(file) == 0) throw new IOException("The file is empty: " + file.getFileName());
        TrackTags fromName = FileNameParser.parse(file);
        try {
            AudioFile audio = AudioFileIO.read(file.toFile());
            AudioHeader header = audio.getAudioHeader();
            double seconds = header == null ? 0 : header.getPreciseTrackLength();
            if (!(seconds > 0) && header != null) seconds = header.getTrackLength();
            if (!(seconds > 0)) seconds = probeSeconds(file);
            Tag tag = audio.getTag();
            if (tag == null || tag.isEmpty()) return new TrackMetadata(fromName, seconds, null, "", "", false);

            String title = first(tag, FieldKey.TITLE);
            TrackTags tags = new TrackTags(title.isBlank() ? fromName.title() : title, orElse(first(tag, FieldKey.ARTIST), fromName.artist()),
                    orElse(first(tag, FieldKey.ALBUM), fromName.album()), first(tag, FieldKey.ALBUM_ARTIST), first(tag, FieldKey.GENRE),
                    orElse(leadingInt(first(tag, FieldKey.TRACK)), fromName.trackNumber()), year(first(tag, FieldKey.YEAR)));
            byte[] image = null;
            String mime = "";
            try {
                Artwork artwork = tag.getFirstArtwork();
                if (artwork != null && artwork.getBinaryData() != null && artwork.getBinaryData().length > 0) {
                    image = artwork.getBinaryData();
                    mime = artwork.getMimeType();
                }
            } catch (RuntimeException e) {
                LOG.fine(() -> "No readable artwork in " + file + ": " + e.getMessage());
            }
            return new TrackMetadata(tags, seconds, image, mime, first(tag, FieldKey.LYRICS), true);
        } catch (Exception | LinkageError taggerFailure) {
            // not a format jaudiotagger understands (or a damaged tag): the engine decides whether it is audio at all
            FileProbe probe = engine.probe(file);
            if (!probe.ok()) {
                throw new IOException("Not a readable audio file: " + file.getFileName() + " (" + describe(taggerFailure) + ")", taggerFailure);
            }
            return new TrackMetadata(fromName, probe.seconds(), null, "", "", false);
        }
    }

    private double probeSeconds(Path file) {
        FileProbe probe = engine.probe(file);
        return probe.ok() ? probe.seconds() : 0;
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
    }

    /** First value of a tag field, "" when absent or not supported by the tag format. */
    static String first(Tag tag, FieldKey key) {
        try {
            String value = tag.getFirst(key);
            return value == null ? "" : value.strip();
        } catch (RuntimeException unsupported) {
            return "";
        }
    }

    private static String orElse(String value, String fallback) { return value.isBlank() ? fallback : value; }

    private static int orElse(int value, int fallback) { return value > 0 ? value : fallback; }

    /** "7", "07/12" and " 7 " all give 7; anything else 0. */
    static int leadingInt(String text) {
        Matcher m = LEADING_INT.matcher(text == null ? "" : text);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** The first four-digit number of a date tag ("2019", "2019-05-01"), or 0. */
    static int year(String text) {
        Matcher m = YEAR.matcher(text == null ? "" : text);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
