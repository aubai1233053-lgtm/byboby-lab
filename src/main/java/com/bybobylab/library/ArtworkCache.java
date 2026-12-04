package com.bybobylab.library;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Cover images extracted from audio files, one image file per album, kept in the application's artwork
 * cache folder. Tracks refer to their cover by the cached file's name (the "artwork key"), so thousands of
 * tracks of the same album share one image and the user interface loads it lazily, off the JavaFX thread.
 */
public final class ArtworkCache {
    private static final Logger LOG = Logger.getLogger(ArtworkCache.class.getName());
    private static final String[] IMAGE_EXTENSIONS = {"jpg", "png", "gif", "bmp"};
    private static final String[] FOLDER_IMAGE_NAMES = {"cover", "folder", "front", "album"};

    private final Path directory;

    public ArtworkCache(Path directory) { this.directory = directory; }

    /**
     * The identity under which a track's cover is cached: its album (per album artist), or the file itself when
     * the album is unknown, so that unrelated loose files never share a picture.
     */
    public static String albumKey(TrackTags tags, Path file) {
        if (tags.album().isBlank()) return "file|" + file.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        String artist = tags.albumArtist().isBlank() ? tags.artist() : tags.albumArtist();
        return "album|" + artist.toLowerCase(Locale.ROOT) + "|" + tags.album().toLowerCase(Locale.ROOT);
    }

    /** Name of the image already cached for an album key, "" when there is none. */
    public String find(String albumKey) {
        String base = hash(albumKey);
        for (String extension : IMAGE_EXTENSIONS) {
            if (Files.isRegularFile(directory.resolve(base + "." + extension))) return base + "." + extension;
        }
        return "";
    }

    /**
     * Caches an embedded image for an album unless one is cached already.
     *
     * @return the artwork key (cached file name), or "" when the data is not a supported image
     */
    public String store(String albumKey, byte[] data) {
        String existing = find(albumKey);
        if (!existing.isEmpty()) return existing;
        String extension = imageType(data);
        if (extension.isEmpty()) return "";
        String name = hash(albumKey) + "." + extension;
        try {
            Files.createDirectories(directory);
            Path temp = Files.createTempFile(directory, "art", ".tmp");
            Files.write(temp, data);
            Files.move(temp, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            return name;
        } catch (IOException e) {
            LOG.warning("Could not cache artwork: " + e.getMessage());
            return "";
        }
    }

    /**
     * Caches the cover image lying next to an audio file (cover / folder / front / album .jpg or .png) when the
     * album has no cached image yet.
     *
     * @return the artwork key, or "" when the folder has no such image
     */
    public String storeFolderImage(String albumKey, Path audioFile) {
        String existing = find(albumKey);
        if (!existing.isEmpty()) return existing;
        Path folder = audioFile.toAbsolutePath().getParent();
        if (folder == null) return "";
        for (String name : FOLDER_IMAGE_NAMES) {
            for (String extension : new String[] {"jpg", "jpeg", "png"}) {
                Path candidate = folder.resolve(name + "." + extension);
                if (!Files.isRegularFile(candidate)) continue;
                try {
                    if (Files.size(candidate) > 20L * 1024 * 1024) continue;
                    String stored = store(albumKey, Files.readAllBytes(candidate));
                    if (!stored.isEmpty()) return stored;
                } catch (IOException e) {
                    LOG.fine(() -> "Could not read " + candidate + ": " + e.getMessage());
                }
            }
        }
        return "";
    }

    /** The cached image file for an artwork key, if it (still) exists. */
    public Optional<Path> file(String artworkKey) {
        if (artworkKey == null || artworkKey.isEmpty()) return Optional.empty();
        Path file = directory.resolve(artworkKey);
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    /** "jpg", "png", "gif" or "bmp" judged by the file signature; "" for anything else. */
    static String imageType(byte[] d) {
        if (d == null || d.length < 12) return "";
        if ((d[0] & 0xff) == 0xff && (d[1] & 0xff) == 0xd8) return "jpg";
        if ((d[0] & 0xff) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "png";
        if (d[0] == 'G' && d[1] == 'I' && d[2] == 'F') return "gif";
        if (d[0] == 'B' && d[1] == 'M') return "bmp";
        return "";
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is not available", e);
        }
    }
}
