package com.bybobylab.presets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Byboby-lab's own folder of cabinet impulse responses ({@code AppPaths.impulseResponses()}).
 *
 * <p>A user impulse response is copied here when it is loaded, and rigs store the path of the copy, so a
 * preset keeps working when the original file is moved, renamed or was on a removable drive.
 */
public final class ImpulseResponseStore {
    /** File types the engine's decoder reads for impulse responses. */
    public static final List<String> EXTENSIONS = List.of(".wav", ".aiff", ".aif", ".flac");
    private static final long MAX_BYTES = 64L * 1024 * 1024;

    private final Path directory;

    public ImpulseResponseStore(Path directory) { this.directory = directory.toAbsolutePath().normalize(); }

    public Path directory() { return directory; }

    /** True when the path points into this store. */
    public boolean contains(Path file) { return file != null && file.toAbsolutePath().normalize().startsWith(directory); }

    /**
     * Copies an impulse response into the store and returns the path of the copy. A file that is already
     * in the store is returned as it is; importing the same content twice reuses the first copy; a
     * different file with the same name gets a numbered name.
     *
     * @throws PresetException when the file is not a supported impulse response
     */
    public synchronized Path importFile(Path source) throws IOException {
        if (source == null || !Files.isRegularFile(source)) throw new PresetException("The impulse response file was not found: " + source);
        Path absolute = source.toAbsolutePath().normalize();
        if (contains(absolute)) return absolute;
        String fileName = absolute.getFileName().toString();
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (EXTENSIONS.stream().noneMatch(lower::endsWith)) {
            throw new PresetException("Impulse responses must be WAV, AIFF or FLAC files (\"" + fileName + "\" is not).");
        }
        long size = Files.size(absolute);
        if (size == 0) throw new PresetException("\"" + fileName + "\" is empty.");
        if (size > MAX_BYTES) {
            throw new PresetException("\"" + fileName + "\" is " + (size / (1024 * 1024)) + " MB - too large for an impulse response. "
                    + "Only the first half second is used; export a short file instead.");
        }
        Files.createDirectories(directory);
        int dot = fileName.lastIndexOf('.');
        String stem = safe(fileName.substring(0, dot)), extension = fileName.substring(dot);
        for (int n = 1; n < 10_000; n++) {
            Path target = directory.resolve(n == 1 ? stem + extension : stem + " (" + n + ")" + extension);
            if (!Files.exists(target)) {
                Files.copy(absolute, target);
                return target;
            }
            if (Files.size(target) == size && Files.mismatch(absolute, target) == -1L) return target;  // identical content is already here
        }
        throw new IOException("Could not find a free file name for " + fileName);
    }

    /**
     * Every impulse response in the store, including those in subfolders (an IR library copied in as
     * "Cabinet\Microphone\file.wav"), sorted by their path inside the store.
     */
    public List<Path> list() {
        if (!Files.isDirectory(directory)) return List.of();
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> result = new ArrayList<>(files.filter(Files::isRegularFile).filter(ImpulseResponseStore::supported).toList());
            result.sort((a, b) -> directory.relativize(a).toString().compareToIgnoreCase(directory.relativize(b).toString()));
            return result;
        } catch (IOException | java.io.UncheckedIOException e) {
            return List.of();
        }
    }

    /** The subfolders between the store and a stored file ("Cabinet", "Microphone"); empty for a file at the top. */
    public List<String> folders(Path file) {
        if (!contains(file)) return List.of();
        Path parent = directory.relativize(file.toAbsolutePath().normalize()).getParent();
        List<String> names = new ArrayList<>();
        if (parent != null) for (Path part : parent) names.add(part.toString());
        return names;
    }

    /**
     * A stored impulse response with the given file name, if there is one (used to relink imported presets).
     * A file at the top of the store wins; otherwise the first match in a subfolder is used.
     */
    public Optional<Path> findByFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) return Optional.empty();
        String wanted = safe(fileName);
        Path candidate = directory.resolve(wanted);
        if (Files.isRegularFile(candidate)) return Optional.of(candidate);
        return list().stream().filter(p -> p.getFileName().toString().equalsIgnoreCase(wanted)).findFirst();
    }

    private static boolean supported(Path file) {
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    /** "C:\...\Vintage 4x12.wav" -> "Vintage 4x12" (accepts either kind of path separator). */
    public static String displayName(String irPath) {
        if (irPath == null || irPath.isBlank()) return "";
        String name = fileName(irPath);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** The last path element, whichever separator the path was written with. */
    public static String fileName(String path) {
        if (path == null) return "";
        int cut = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return cut >= 0 ? path.substring(cut + 1) : path;
    }

    private static String safe(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return cleaned.isEmpty() ? "impulse response" : cleaned;
    }
}
