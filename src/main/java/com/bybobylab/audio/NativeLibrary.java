package com.bybobylab.audio;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Locates and loads {@code bybobylab_audio.dll}. */
public final class NativeLibrary {
    private static final Logger LOG = Logger.getLogger(NativeLibrary.class.getName());
    public static final String FILE_NAME = "bybobylab_audio.dll";

    private static boolean attempted;
    private static boolean loaded;
    private static String failure = "";
    private static Path loadedFrom;

    private NativeLibrary() {}

    /** Loads the library once. Returns whether it is available. */
    public static synchronized boolean load() {
        if (attempted) return loaded;
        attempted = true;
        StringBuilder tried = new StringBuilder();
        for (Path candidate : candidates()) {
            if (!Files.isRegularFile(candidate)) continue;
            try {
                System.load(candidate.toAbsolutePath().toString());
                loaded = true;
                loadedFrom = candidate.toAbsolutePath();
                LOG.info(() -> "Audio engine loaded from " + loadedFrom);
                return true;
            } catch (UnsatisfiedLinkError e) {
                tried.append(candidate).append(": ").append(e.getMessage()).append("; ");
                LOG.log(Level.WARNING, "Could not load " + candidate, e);
            }
        }
        try {
            System.loadLibrary("bybobylab_audio");
            loaded = true;
            return true;
        } catch (UnsatisfiedLinkError e) {
            failure = tried.length() > 0 ? tried.toString() : FILE_NAME + " was not found next to the application. Run scripts\\build.ps1.";
            LOG.warning("Audio engine unavailable: " + failure);
            return false;
        }
    }

    public static synchronized String failureReason() { return failure; }

    public static synchronized Path loadedFrom() { return loadedFrom; }

    private static List<Path> candidates() {
        List<Path> list = new ArrayList<>();
        String override = System.getProperty("bybobylab.native.dir");
        if (override != null && !override.isBlank()) list.add(Path.of(override, FILE_NAME));
        try {
            Path code = Path.of(NativeLibrary.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(code) ? code : code.getParent();
            if (dir != null) {
                list.add(dir.resolve(FILE_NAME));
                list.add(dir.resolve("native").resolve(FILE_NAME));
                if (dir.getParent() != null) {
                    list.add(dir.getParent().resolve(FILE_NAME));
                    list.add(dir.getParent().resolve("native").resolve(FILE_NAME));
                    // running from target/classes inside the source tree
                    list.add(dir.getParent().resolveSibling("native-audio").resolve("build").resolve(FILE_NAME));
                }
            }
        } catch (URISyntaxException | RuntimeException ignored) {
            // fall through to the working-directory candidates
        }
        Path cwd = Path.of("").toAbsolutePath();
        list.add(cwd.resolve("native").resolve(FILE_NAME));
        list.add(cwd.resolve("native-audio").resolve("build").resolve(FILE_NAME));
        list.add(cwd.resolve(FILE_NAME));
        return list;
    }
}
