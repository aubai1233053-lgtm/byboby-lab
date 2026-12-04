package com.bybobylab.playback;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.library.MusicFixture;
import com.bybobylab.library.Track;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Play history, the statistics computed from it, and the waveform overview cache. */
class HistoryServiceTest {
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static long at(LocalDate day, int hour) { return day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli(); }

    @Test
    void statisticsRankTracksArtistsAndAlbumsAndTotalEachDay(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            f.taggedTone("s/1.wav", "Anthem", "Alpha", "First", "Rock", 1, 2000);
            f.taggedTone("s/2.wav", "Ballad", "Alpha", "First", "Rock", 2, 2000);
            f.taggedTone("s/3.wav", "Chant", "Beta", "Second", "Folk", 1, 2001);
            f.taggedTone("s/4.wav", "Never Played", "Gamma", "Third", "Pop", 1, 2002);
            f.importPaths(f.musicFolder());
            Track anthem = f.library.search("anthem").get(0), ballad = f.library.search("ballad").get(0), chant = f.library.search("chant").get(0);

            LocalDate today = LocalDate.of(2026, 3, 15);
            long now = at(today, 20);
            f.history.recordPlay(anthem.id(), at(today, 9), 200);
            f.history.recordPlay(anthem.id(), at(today, 10), 180);
            f.history.recordPlay(chant.id(), at(today, 11), 100);
            f.history.recordPlay(anthem.id(), at(today.minusDays(1), 23), 190);
            f.history.recordPlay(ballad.id(), at(today.minusDays(2), 8), 240);
            f.history.recordPlay(chant.id(), at(today.minusDays(2), 9), 110);
            long old = f.history.recordPlay(chant.id(), at(today.minusDays(40), 12), 5);
            f.history.updateListened(old, 120);

            ListeningStats week = f.history.statistics(7, 2, ZoneOffset.UTC, now);
            assertEquals(6, week.plays());
            assertEquals(1020.0, week.seconds(), 1e-6);
            assertEquals(3, week.tracks());
            assertEquals(2, week.artists());
            assertEquals(List.of("Anthem", "Chant"), week.topTracks().stream().map(ListeningStats.Ranked::name).toList(), "rankings are cut to the requested length");
            assertEquals(3, week.topTracks().get(0).plays());
            assertEquals(570.0, week.topTracks().get(0).seconds(), 1e-6);
            assertEquals("Alpha", week.topTracks().get(0).detail());
            assertEquals(anthem.id(), week.topTracks().get(0).trackId());
            assertEquals(List.of("Alpha", "Beta"), week.topArtists().stream().map(ListeningStats.Ranked::name).toList());
            assertEquals(4, week.topArtists().get(0).plays());
            assertEquals(List.of("First", "Second"), week.topAlbums().stream().map(ListeningStats.Ranked::name).toList());
            assertEquals("Alpha", week.topAlbums().get(0).detail());

            // one entry per day of the period, oldest first, including the silent days
            assertEquals(7, week.days().size());
            assertEquals(today.minusDays(6), week.days().get(0).date());
            assertEquals(today, week.days().get(6).date());
            assertArrayEquals(new int[] {0, 0, 0, 0, 2, 1, 3}, week.days().stream().mapToInt(ListeningStats.Day::plays).toArray());
            assertEquals(350.0, week.days().get(4).seconds(), 1e-6);
            assertEquals(480.0, week.days().get(6).seconds(), 1e-6);

            // all time: the old play counts (with its corrected listening time); the chart covers the last 30 days
            ListeningStats all = f.history.statistics(0, 10, ZoneOffset.UTC, now);
            assertEquals(7, all.plays());
            assertEquals(1140.0, all.seconds(), 1e-6);
            assertEquals(30, all.days().size());
            assertEquals(3, all.topTracks().size());
            assertEquals(List.of("Anthem", "Chant", "Ballad"), all.topTracks().stream().map(ListeningStats.Ranked::name).toList());

            // days are calendar days of the given time zone: 23:00 UTC is already tomorrow in Tokyo
            ListeningStats tokyo = f.history.statistics(7, 5, java.time.ZoneId.of("Asia/Tokyo"), now);
            assertEquals(LocalDate.of(2026, 3, 16), tokyo.days().get(6).date());
            assertEquals(4, tokyo.days().get(5).plays());
            assertEquals(0, tokyo.days().get(6).plays());
            assertEquals(6, tokyo.days().stream().mapToInt(ListeningStats.Day::plays).sum());

            assertTrue(f.history.statistics(7, 5, ZoneOffset.UTC, now - 400 * DAY).isEmpty());
            assertEquals(3, f.library.track(anthem.id()).orElseThrow().playCount());
            assertEquals(at(today, 10), f.library.track(anthem.id()).orElseThrow().lastPlayedAt());
        }
    }

    @Test
    void waveformOverviewsAreComputedOnceAndThenReadFromTheCache(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Path file = f.tone("w/tone.wav");
            AtomicInteger computed = new AtomicInteger();
            AudioEngine engine = MusicFixture.intercept(f.engine, "computePeaks", args -> {
                computed.incrementAndGet();
                float[] peaks = new float[(Integer) args[1] * 2];
                for (int i = 0; i < peaks.length; i++) peaks[i] = (i % 2 == 0 ? -1 : 1) * (i % 100) / 100f;
                return peaks;
            });
            Path cacheDir = dir.resolve("peaks");
            WaveformCache cache = new WaveformCache(engine, cacheDir, f.io);
            float[] first = cache.peaks(file).get(10, TimeUnit.SECONDS);
            assertEquals(WaveformCache.BUCKETS * 2, first.length);
            assertEquals(1, computed.get());
            float[] second = new WaveformCache(engine, cacheDir, f.io).peaks(file).get(10, TimeUnit.SECONDS);
            assertArrayEquals(first, second, 0f);
            assertEquals(1, computed.get(), "the second request is served from disk");

            // a modified file gets a fresh overview
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 60_000));
            cache.peaks(file).get(10, TimeUnit.SECONDS);
            assertEquals(2, computed.get());

            // failures are an empty overview, never an exception, and are not cached
            assertEquals(0, cache.peaks(dir.resolve("missing.wav")).get(10, TimeUnit.SECONDS).length);
            WaveformCache silent = new WaveformCache(f.engine, dir.resolve("peaks2"), f.io);  // the null engine cannot decode
            assertEquals(0, silent.peaks(file).get(10, TimeUnit.SECONDS).length);
            if (Files.exists(dir.resolve("peaks2"))) {
                try (var cached = Files.list(dir.resolve("peaks2"))) {
                    assertTrue(cached.findAny().isEmpty());
                }
            }
        }
    }
}
