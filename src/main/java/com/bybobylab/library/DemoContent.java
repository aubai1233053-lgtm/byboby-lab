package com.bybobylab.library;

import com.bybobylab.playback.HistoryService;
import com.bybobylab.playback.QueueStore;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.imageio.ImageIO;

/**
 * Sample content for demo mode ({@code -Dbybobylab.demo=true}): a dozen short generated pieces in a few
 * artist / album folders with real tags, cover images, synchronised lyrics for one of them, two playlists,
 * a few favourites, some listening history and a saved queue - enough to judge every screen of the music
 * workspace without real material. Only ever used when the library is empty and demo mode is on.
 */
final class DemoContent {
    private static final Logger LOG = Logger.getLogger(DemoContent.class.getName());
    private static final int SAMPLE_RATE = 22050;

    private record Piece(String title, double rootHz, int[] chord, double noteSeconds, double seconds) {}

    private record Release(String artist, String album, String genre, int year, Color from, Color to, int motif, List<Piece> pieces) {}

    private static final int[] MAJOR7 = {0, 4, 7, 11, 12, 7, 4, 11}, MINOR7 = {0, 3, 7, 10, 12, 10, 7, 3}, SUS = {0, 5, 7, 12, 14, 12, 7, 5},
            MINOR9 = {0, 3, 7, 10, 14, 10, 7, 3}, POWER = {0, 7, 12, 7, 0, 7, 12, 19}, SIXTH = {0, 4, 7, 9, 12, 9, 7, 4};

    private static final List<Release> RELEASES = List.of(
            new Release("Aurora Drive", "Midnight Circuits", "Synthwave", 2023, new Color(0x1e, 0xa7, 0xff), new Color(0x5b, 0x2c, 0xd6), 0, List.of(
                    new Piece("Neon Skyline", 220.00, MINOR7, 0.24, 24), new Piece("Night Transit", 196.00, MINOR9, 0.20, 20),
                    new Piece("Afterglow", 174.61, MAJOR7, 0.30, 22))),
            new Release("Aurora Drive", "Signal Bloom", "Electronic", 2024, new Color(0x2d, 0xe2, 0xe6), new Color(0x0f, 0x6a, 0xa8), 1, List.of(
                    new Piece("First Light", 261.63, SUS, 0.22, 18), new Piece("Glass Horizon", 233.08, MAJOR7, 0.26, 21))),
            new Release("The Copper Strings", "Open Tunings", "Acoustic", 2021, new Color(0xf5, 0xb8, 0x3d), new Color(0x8a, 0x3b, 0x12), 2, List.of(
                    new Piece("Riverbend", 146.83, SIXTH, 0.28, 19), new Piece("Cedar & Smoke", 164.81, SUS, 0.32, 23),
                    new Piece("Harvest Moon Waltz", 130.81, MAJOR7, 0.36, 20))),
            new Release("Static Harbor", "Low Tide Sessions", "Rock", 2022, new Color(0xff, 0x4d, 0x5e), new Color(0x2a, 0x10, 0x3a), 3, List.of(
                    new Piece("Breakwater", 110.00, POWER, 0.18, 17), new Piece("Salt and Iron", 123.47, POWER, 0.21, 19))),
            new Release("Mara Linde Trio", "Blue Hours", "Jazz", 2019, new Color(0x35, 0xd6, 0x8a), new Color(0x0d, 0x2b, 0x45), 4, List.of(
                    new Piece("Quarter Past Blue", 185.00, MINOR9, 0.34, 22), new Piece("Velvet Stairs", 207.65, SIXTH, 0.30, 18))));

    private static final String DEMO_LRC = """
            [ar:Aurora Drive]
            [ti:Neon Skyline]
            [al:Midnight Circuits]
            [00:00.50]City lights are waking up below
            [00:03.40]Every window holds a little glow
            [00:06.30]We are riding on a wire of sound
            [00:09.20]Feet above the ever-turning ground
            [00:12.10][00:18.00]Neon skyline, carry me home
            [00:15.00]Through the static and the chrome
            [00:21.00]Until the morning lets us go
            """;

    private DemoContent() {}

    /** Generates the files below {@code folder} (if they are not there yet), imports them and adds the extras. */
    static void seed(Path folder, LibraryService library, PlaylistService playlists, HistoryService history, QueueStore queueStore) {
        try {
            generateFiles(folder);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Demo content could not be generated", e);
            return;
        }
        ImportJob.Result imported = library.importPaths(List.of(folder)).join();
        LOG.info(() -> "Demo library: " + imported.summary());

        List<Track> all = library.allTracks();
        if (all.isEmpty()) return;
        List<Long> night = new ArrayList<>(), morning = new ArrayList<>();
        for (String title : List.of("Neon Skyline", "Quarter Past Blue", "Night Transit", "Glass Horizon", "Velvet Stairs", "Afterglow")) byTitle(all, title).ifPresent(t -> night.add(t.id()));
        for (String title : List.of("Riverbend", "First Light", "Harvest Moon Waltz", "Cedar & Smoke")) byTitle(all, title).ifPresent(t -> morning.add(t.id()));
        if (playlists.playlists().isEmpty()) {
            playlists.addTracks(playlists.create("Late Night Drive").id(), night);
            playlists.addTracks(playlists.create("Acoustic Morning").id(), morning);
        }
        for (String title : List.of("Neon Skyline", "Riverbend", "Quarter Past Blue", "Breakwater")) byTitle(all, title).ifPresent(t -> library.setFavorite(t.id(), true));

        // two weeks of listening, denser for a few favourites, so that the statistics have a shape
        Random random = new Random(7);
        long now = System.currentTimeMillis(), day = 24L * 60 * 60 * 1000;
        int[] weights = new int[all.size()];
        for (int i = 0; i < all.size(); i++) weights[i] = 1 + random.nextInt(3) + (all.get(i).favorite() ? 4 : 0);
        for (int d = 13; d >= 0; d--) {
            int plays = 2 + random.nextInt(7) + (d % 7 < 2 ? 3 : 0);
            for (int p = 0; p < plays; p++) {
                Track t = all.get(weighted(weights, random));
                long when = now - d * day - random.nextInt((int) (day / 3)) - 60_000L;
                history.recordPlay(t.id(), when, t.durationSeconds() * (0.6 + 0.4 * random.nextDouble()));
            }
        }

        List<Long> queue = new ArrayList<>(night);
        if (!queue.isEmpty()) queueStore.save(queue, 0, 8.5);
    }

    private static Optional<Track> byTitle(List<Track> tracks, String title) { return tracks.stream().filter(t -> t.title().equals(title)).findFirst(); }

    private static int weighted(int[] weights, Random random) {
        int total = 0;
        for (int w : weights) total += w;
        int pick = random.nextInt(total);
        for (int i = 0; i < weights.length; i++) {
            pick -= weights[i];
            if (pick < 0) return i;
        }
        return weights.length - 1;
    }

    // ------------------------------------------------------------------ files
    private static void generateFiles(Path folder) throws IOException {
        for (Release release : RELEASES) {
            Path albumFolder = folder.resolve(release.artist()).resolve(release.album());
            Files.createDirectories(albumFolder);
            Path cover = albumFolder.resolve("cover.png");
            if (!Files.exists(cover)) ImageIO.write(coverImage(release), "png", cover.toFile());
            int number = 1;
            for (Piece piece : release.pieces()) {
                Path file = albumFolder.resolve(String.format("%02d %s.wav", number, piece.title().replace("&", "and")));
                if (!Files.exists(file)) {
                    Files.write(file, wav(piece));
                    MetadataWriter.Result tagged = MetadataWriter.write(file, new TrackTags(piece.title(), release.artist(), release.album(),
                            release.artist(), release.genre(), number, release.year()));
                    if (!tagged.written()) LOG.warning("Demo file could not be tagged: " + tagged.problem());
                }
                if (piece.title().equals("Neon Skyline")) {
                    Path lrc = albumFolder.resolve(FileNameParser.baseName(file) + ".lrc");
                    if (!Files.exists(lrc)) Files.writeString(lrc, DEMO_LRC, StandardCharsets.UTF_8);
                }
                number++;
            }
        }
    }

    /** A plucked arpeggio over a soft bass note: 16-bit mono PCM. */
    private static byte[] wav(Piece piece) {
        int frames = (int) Math.round(piece.seconds() * SAMPLE_RATE);
        int noteFrames = (int) Math.round(piece.noteSeconds() * SAMPLE_RATE);
        ByteBuffer b = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + frames * 2).put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(frames * 2);
        int[] progression = {0, 0, 5, 3};  // root movement per bar, in semitones
        for (int i = 0; i < frames; i++) {
            int note = i / noteFrames;
            int bar = (note / piece.chord().length) % progression.length;
            double t = (i % noteFrames) / (double) SAMPLE_RATE;
            double hz = piece.rootHz() * Math.pow(2, (piece.chord()[note % piece.chord().length] + progression[bar]) / 12.0);
            double bassHz = piece.rootHz() / 2 * Math.pow(2, progression[bar] / 12.0);
            double pluck = Math.exp(-5.0 * t) * (Math.sin(2 * Math.PI * hz * t) + 0.35 * Math.sin(4 * Math.PI * hz * t) + 0.12 * Math.sin(6 * Math.PI * hz * t));
            double bass = 0.45 * Math.sin(2 * Math.PI * bassHz * i / SAMPLE_RATE);
            double fade = Math.min(1.0, Math.min(i, frames - i) / (SAMPLE_RATE * 0.6));
            double swell = 0.75 + 0.25 * Math.sin(2 * Math.PI * i / (SAMPLE_RATE * 6.0));
            b.putShort((short) Math.round(32767 * 0.42 * fade * swell * (pluck + bass)));
        }
        return b.array();
    }

    /** A simple abstract cover: diagonal gradient with a geometric motif. */
    private static BufferedImage coverImage(Release release) {
        int size = 480;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, release.from(), size, size, release.to()));
        g.fillRect(0, 0, size, size);
        g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 0), 0, size, new Color(0, 0, 0, 150)));
        g.fillRect(0, 0, size, size);
        g.setColor(new Color(255, 255, 255, 70));
        switch (release.motif()) {
            case 0 -> {  // horizon lines
                for (int i = 0; i < 9; i++) {
                    g.setStroke(new BasicStroke(2f + i * 0.9f));
                    int y = 250 + i * i * 3 + i * 6;
                    g.drawLine(0, y, size, y);
                }
                g.setColor(new Color(255, 255, 255, 200));
                g.fillOval(170, 100, 140, 140);
            }
            case 1 -> {  // concentric rings
                for (int r = 40; r < 360; r += 44) {
                    g.setStroke(new BasicStroke(5f));
                    g.drawOval(size / 2 - r, size / 2 - r, r * 2, r * 2);
                }
            }
            case 2 -> {  // strings
                for (int i = 0; i < 6; i++) {
                    g.setStroke(new BasicStroke(1.5f + i));
                    g.drawLine(90 + i * 60, 0, 60 + i * 72, size);
                }
                g.setColor(new Color(20, 10, 0, 150));
                g.fillOval(140, 150, 200, 200);
            }
            case 3 -> {  // jagged wave
                g.setStroke(new BasicStroke(7f));
                int[] xs = new int[13], ys = new int[13];
                for (int i = 0; i < 13; i++) {
                    xs[i] = i * 40;
                    ys[i] = 240 + (i % 2 == 0 ? -1 : 1) * (30 + (i * 37) % 90);
                }
                g.drawPolyline(xs, ys, 13);
            }
            default -> {  // overlapping discs
                g.fillOval(60, 120, 240, 240);
                g.setColor(new Color(255, 255, 255, 45));
                g.fillOval(190, 90, 240, 240);
            }
        }
        g.dispose();
        return image;
    }
}
