package com.bybobylab.ui.music;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javafx.scene.image.Image;

/**
 * Cover images for the interface. Images are decoded by JavaFX in the background (never on the JavaFX
 * thread), scaled down to the size class they are shown at, and kept in a small most-recently-used cache so
 * that scrolling through albums does not load the same file again and again. JavaFX thread only.
 */
final class ArtworkImages {
    private static final int MAX_CACHED = 260;
    private static final int SMALL = 128, LARGE = 560;

    private final Path directory;
    private final Map<String, Image> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) { return size() > MAX_CACHED; }
    };

    ArtworkImages(Path directory) { this.directory = directory; }

    /**
     * The image for an artwork key, loading in the background if it is not cached yet. Returns null for an empty
     * key; an image whose file is missing reports {@link Image#isError()} once loading has failed.
     *
     * @param displaySize the edge length it will be shown at (decides which of two decode sizes is used)
     */
    Image image(String artworkKey, double displaySize) {
        if (artworkKey == null || artworkKey.isEmpty()) return null;
        int size = displaySize <= 100 ? SMALL : LARGE;
        return cache.computeIfAbsent(artworkKey + "@" + size,
                k -> new Image(directory.resolve(artworkKey).toUri().toString(), size, size, true, true, true));
    }
}
