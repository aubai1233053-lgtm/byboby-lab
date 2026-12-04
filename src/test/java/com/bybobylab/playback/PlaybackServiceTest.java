package com.bybobylab.playback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.library.MusicFixture;
import com.bybobylab.library.Track;
import com.bybobylab.settings.SettingKeys;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The player on top of a {@code NullAudioEngine}: transport, queue, gapless hand-over, history, persistence. */
class PlaybackServiceTest {

    private static String title(PlaybackService p) { return p.current().map(Track::title).orElse("-"); }

    private static List<String> queueTitles(PlaybackService p) { return p.queue().stream().map(e -> e.track().title()).toList(); }

    // ------------------------------------------------------------------ transport
    @Test
    void playPauseStopSeekAndSkip(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            PlaybackService p = f.playback();
            List<String> changes = new ArrayList<>();
            Runnable unsubscribe = p.addTrackListener(t -> changes.add(t.map(Track::title).orElse("none")));

            assertTrue(p.current().isEmpty());
            p.play();
            assertEquals(1, f.messages.size(), "playing an empty queue explains itself");

            p.playNow(songs, 1);
            assertEquals("Song 2", title(p));
            assertEquals(1, p.currentIndex());
            assertTrue(p.isPlaying());
            assertEquals(songs.get(1).path(), f.engine.musicFile());
            assertEquals(MusicState.PLAYING, f.engine.musicState().state());
            assertEquals(180.0, p.duration(), 1e-9, "the engine's duration replaces the tag's");

            f.listen(p, 10);
            assertEquals(10.0, p.position(), 1e-6);
            p.pause();
            assertFalse(p.isPlaying());
            assertEquals(MusicState.PAUSED, f.engine.musicState().state());
            p.togglePlayPause();
            assertTrue(p.isPlaying());

            p.seek(100);
            f.tick(p);
            assertEquals(100.0, p.position(), 1e-6);
            p.seek(5000);
            assertEquals(180.0, f.engine.musicState().position(), 1e-6, "seeks are limited to the track");

            p.previous();  // more than three seconds in: restart
            assertEquals("Song 2", title(p));
            assertEquals(0.0, f.engine.musicState().position(), 1e-6);
            p.previous();  // at the start: previous track
            assertEquals("Song 1", title(p));
            p.previous();  // first track: stays, from the start
            assertEquals("Song 1", title(p));
            p.next();
            p.next();
            assertEquals("Song 3", title(p));
            p.next();      // end of the queue without repeat: nothing happens
            assertEquals("Song 3", title(p));
            assertTrue(p.isPlaying());

            p.stop();
            assertFalse(p.isPlaying());
            assertEquals(MusicState.STOPPED, f.engine.musicState().state());
            assertEquals(0.0, p.position(), 1e-9);
            p.play();
            assertTrue(p.isPlaying());

            assertEquals(List.of("Song 2", "Song 1", "Song 2", "Song 3"), changes);
            unsubscribe.run();
            p.previous();
            assertEquals(4, changes.size(), "an unsubscribed listener hears nothing");
            // skipping while paused keeps the player paused
            p.pause();
            p.next();
            assertEquals("Song 3", title(p));
            assertFalse(p.isPlaying());
            assertEquals(MusicState.PAUSED, f.engine.musicState().state());
        }
    }

    @Test
    void cueLoadsPausedAtTheStart(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(2);
            PlaybackService p = f.playback(() -> "no device");  // cueing needs no output device
            p.cue(songs, 1);
            assertEquals("Song 2", title(p));
            assertFalse(p.isPlaying());
            assertEquals(MusicState.PAUSED, f.engine.musicState().state());
            assertEquals(songs.get(1).path(), f.engine.musicFile());
            assertEquals(0.0, f.engine.musicState().position(), 1e-9);
            assertTrue(f.messages.isEmpty());
        }
    }

    @Test
    void playingWithoutAnOutputDeviceFailsVisibly(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(2);
            String[] problem = {"No audio output device is running"};
            PlaybackService p = f.playback(() -> problem[0]);
            p.playNow(songs, 0);
            assertEquals(List.of("No audio output device is running"), f.messages);
            assertEquals("Song 1", title(p), "the track is still selected");
            assertFalse(p.isPlaying());
            assertEquals(MusicState.PAUSED, f.engine.musicState().state());
            p.play();
            p.jumpTo(1);
            assertEquals(3, f.messages.size());
            assertFalse(p.isPlaying());

            problem[0] = "";  // the device came up
            p.play();
            assertTrue(p.isPlaying());
            assertEquals(MusicState.PLAYING, f.engine.musicState().state());
            assertEquals(3, f.messages.size());
        }
    }

    // ------------------------------------------------------------------ gapless and the end of tracks
    @Test
    void gaplessHandOverFollowsTheEngineSerialThroughTheQueue(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            PlaybackService p = f.playback();
            List<String> changes = new ArrayList<>();
            p.addTrackListener(t -> changes.add(t.map(Track::title).orElse("none")));
            p.playNow(songs, 0);
            assertEquals(songs.get(1).path(), f.engine.queuedNext(), "the successor is prepared while the first track plays");
            int opens = count(f, "musicOpen");

            f.finishTrack(p);
            assertEquals("Song 2", title(p));
            assertTrue(p.isPlaying());
            assertEquals(songs.get(2).path(), f.engine.queuedNext());
            assertEquals(0.0, p.position(), 1e-6);
            f.finishTrack(p);
            assertEquals("Song 3", title(p));
            assertNull(f.engine.queuedNext(), "nothing follows the last track when repeat is off");
            assertEquals(opens, count(f, "musicOpen"), "hand-overs happen inside the engine, without opening files again");

            // the queue ends: back to the first track, loaded but not playing
            f.finishTrack(p);
            assertEquals("Song 1", title(p));
            assertFalse(p.isPlaying());
            assertEquals(songs.get(0).path(), f.engine.musicFile());
            assertEquals(MusicState.PAUSED, f.engine.musicState().state());
            assertEquals(List.of("Song 1", "Song 2", "Song 3", "Song 1"), changes);
            p.play();
            assertTrue(p.isPlaying());
        }
    }

    @Test
    void repeatAllWrapsAndRepeatOneRepeatsGaplessly(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(2);
            PlaybackService p = f.playback();
            p.setRepeat(RepeatMode.ALL);
            assertEquals("all", f.settings.getString(SettingKeys.PLAYBACK_REPEAT, ""));
            p.playNow(songs, 1);
            assertEquals(songs.get(0).path(), f.engine.queuedNext(), "after the last track the first one follows");
            f.finishTrack(p);
            assertEquals("Song 1", title(p));
            assertTrue(p.isPlaying());

            p.setRepeat(RepeatMode.ONE);
            assertEquals(songs.get(0).path(), f.engine.queuedNext(), "changing the mode re-prepares the successor");
            int changes[] = {0};
            p.addTrackListener(t -> changes[0]++);
            f.finishTrack(p);
            f.finishTrack(p);
            assertEquals("Song 1", title(p));
            assertEquals(2, changes[0], "each repetition is announced");
            p.next();
            assertEquals("Song 2", title(p), "a manual skip leaves the repeated track");

            p.setRepeat(RepeatMode.OFF);
            assertNull(f.engine.queuedNext());
        }
    }

    @Test
    void withoutGaplessTheNextTrackIsOpenedWhenTheEngineEnds(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(2);
            f.settings.put(SettingKeys.PLAYBACK_GAPLESS, false);
            PlaybackService p = f.playback();
            assertFalse(p.gapless());
            p.playNow(songs, 0);
            assertNull(f.engine.queuedNext());
            int opens = count(f, "musicOpen");
            f.finishTrack(p);
            assertEquals("Song 2", title(p));
            assertTrue(p.isPlaying());
            assertEquals(opens + 1, count(f, "musicOpen"));
            assertEquals(MusicState.PLAYING, f.engine.musicState().state());

            // switching the setting on in the Settings workspace takes effect immediately
            p.previous();
            assertEquals("Song 1", title(p));
            f.settings.put(SettingKeys.PLAYBACK_GAPLESS, true);
            assertTrue(p.gapless());
            assertEquals(songs.get(1).path(), f.engine.queuedNext());
        }
    }

    @Test
    void positionJumpsAndSpeedChangesAreNotTrackChanges(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(2);
            PlaybackService p = f.playback();
            int[] changes = {0};
            p.playNow(songs, 0);
            p.addTrackListener(t -> changes[0]++);
            // a loop set directly on the engine: the position keeps jumping back near the end of the file
            for (int pass = 0; pass < 5; pass++) {
                f.engine.musicSeek(170);
                f.tick(p);
                f.listen(p, 9);
                f.engine.musicSeek(0);  // backwards, to the very start
                f.tick(p);
            }
            // half speed and double speed: the position advances slower or faster than the wall clock
            for (int i = 0; i < 50; i++) {
                f.engine.simulateMusicAdvance(i % 2 == 0 ? 0.015 : 0.066);
                f.tick(p);
            }
            assertEquals("Song 1", title(p));
            assertEquals(0, changes[0]);
            assertTrue(p.isPlaying());
            assertEquals(songs.get(1).path(), f.engine.queuedNext());
        }
    }

    // ------------------------------------------------------------------ queue editing and shuffle
    @Test
    void queueCanBeEditedWhilePlaying(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> s = f.songs(6);
            PlaybackService p = f.playback();
            int[] queueEvents = {0};
            p.addQueueListener(() -> queueEvents[0]++);

            p.addToQueue(List.of(s.get(0), s.get(1)));  // into an empty queue: loaded, not started
            assertEquals("Song 1", title(p));
            assertFalse(p.isPlaying());
            p.play();

            p.playNext(List.of(s.get(4)));
            assertEquals(List.of("Song 1", "Song 5", "Song 2"), queueTitles(p));
            assertEquals(s.get(4).path(), f.engine.queuedNext(), "play-next changes the gapless successor");
            p.addToQueue(List.of(s.get(5), s.get(2)));
            assertEquals(List.of("Song 1", "Song 5", "Song 2", "Song 6", "Song 3"), queueTitles(p));

            p.moveInQueue(4, 1);
            assertEquals(List.of("Song 1", "Song 3", "Song 5", "Song 2", "Song 6"), queueTitles(p));
            assertEquals(s.get(2).path(), f.engine.queuedNext());
            p.removeFromQueue(1);
            assertEquals(s.get(4).path(), f.engine.queuedNext());
            assertEquals("Song 1", title(p));

            p.removeFromQueue(0);  // the playing entry: playback continues with the next one
            assertEquals("Song 5", title(p));
            assertTrue(p.isPlaying());
            assertEquals(s.get(4).path(), f.engine.musicFile());

            p.jumpTo(2);
            assertEquals("Song 6", title(p));
            assertTrue(p.isPlaying());
            p.clearQueue();
            assertEquals(List.of("Song 6"), queueTitles(p));
            assertEquals("Song 6", title(p));
            assertNull(f.engine.queuedNext());

            p.removeFromQueue(0);  // nothing left
            assertTrue(p.current().isEmpty());
            assertTrue(p.queue().isEmpty());
            assertFalse(p.isPlaying());
            assertNull(f.engine.musicFile());
            assertTrue(queueEvents[0] >= 8);
        }
    }

    @Test
    void shuffleReordersTheUpcomingTracksAndIsPersisted(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(12);
            PlaybackService p = f.playback();
            p.playNow(songs, 4);
            List<String> ordered = queueTitles(p);
            p.setShuffle(true);
            assertTrue(f.settings.getBoolean(SettingKeys.PLAYBACK_SHUFFLE, false));
            assertEquals("Song 5", title(p));
            assertEquals(0, p.currentIndex());
            assertEquals(12, queueTitles(p).stream().distinct().count());
            assertFalse(ordered.equals(queueTitles(p)));
            // the engine's successor is whatever now follows in the shuffled order
            assertEquals(p.queue().get(1).track().path(), f.engine.queuedNext());
            f.finishTrack(p);
            assertEquals(1, p.currentIndex());

            String playing = title(p);
            f.settings.put(SettingKeys.PLAYBACK_SHUFFLE, false);  // as the Settings workspace would
            assertFalse(p.shuffle());
            assertEquals(ordered, queueTitles(p));
            assertEquals(playing, title(p));

            // with shuffle on, a new selection starts with the chosen track
            p.setShuffle(true);
            p.playNow(songs, 9);
            assertEquals("Song 10", title(p));
            assertEquals("Song 10", queueTitles(p).get(0));
        }
    }

    // ------------------------------------------------------------------ history
    @Test
    void aPlayIsRecordedAfterThirtySecondsOrHalfTheTrack(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            PlaybackService p = f.playback();
            p.playNow(songs, 0);
            f.listen(p, 29);
            assertEquals(0, f.library.track(songs.get(0).id()).orElseThrow().playCount());
            f.listen(p, 1.5);
            Track played = f.library.track(songs.get(0).id()).orElseThrow();
            assertEquals(1, played.playCount());
            assertEquals(f.now.get(), played.lastPlayedAt());
            f.listen(p, 60);
            assertEquals(1, f.library.track(songs.get(0).id()).orElseThrow().playCount(), "one play per stay on a track");
            assertEquals(1, p.current().orElseThrow().playCount(), "the queue shows the fresh play count");

            // skipping after a few seconds is not a play; seeking does not count as listening
            p.next();
            f.listen(p, 5);
            p.seek(150);
            f.tick(p);
            f.listen(p, 5);
            p.next();
            assertEquals(0, f.library.track(songs.get(1).id()).orElseThrow().playCount());

            // a short track counts after half its length
            f.engine.setSimulatedDuration(20);
            p.playNow(songs, 2);
            f.listen(p, 9);
            assertEquals(0, f.library.track(songs.get(2).id()).orElseThrow().playCount());
            f.listen(p, 1.5);
            assertEquals(1, f.library.track(songs.get(2).id()).orElseThrow().playCount());

            // the listening time of the first play was completed when the track was left
            ListeningStats stats = f.history.statistics(0, 10, java.time.ZoneOffset.UTC, f.now.get());
            assertEquals(2, stats.plays());
            assertEquals(90.5 + 10.5, stats.seconds(), 0.6);
        }
    }

    // ------------------------------------------------------------------ persistence
    @Test
    void queueAndPositionAreRestoredPausedOnTheNextStart(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(4, 60.0);
            PlaybackService first = f.playback();
            first.playNow(songs, 2);
            first.playNext(List.of(songs.get(0)));
            f.listen(first, 42);
            first.pause();
            f.shutDown(first);

            int opensBefore = count(f, "musicOpen"), playsBefore = count(f, "musicPlay");
            PlaybackService second = f.playback();
            assertTrue(second.current().isEmpty(), "nothing is restored unless asked for");
            second.restoreSavedQueue();
            assertEquals(List.of("Song 1", "Song 2", "Song 3", "Song 1", "Song 4"), queueTitles(second));
            assertEquals(2, second.currentIndex());
            assertEquals("Song 3", title(second));
            assertEquals(42.0, second.position(), 0.01);
            assertFalse(second.isPlaying());
            assertEquals(opensBefore, count(f, "musicOpen"), "restoring must not touch the engine, let alone start playback");
            assertEquals(playsBefore, count(f, "musicPlay"));
            second.tick(f.engine.musicState());
            assertEquals(42.0, second.position(), 0.01, "the engine's old state does not disturb the restored position");

            second.play();
            assertTrue(second.isPlaying());
            assertEquals(songs.get(2).path(), f.engine.musicFile());
            assertEquals(42.0, f.engine.musicState().position(), 0.01, "playback resumes where it stopped");
            assertEquals(songs.get(0).path(), f.engine.queuedNext());
            f.shutDown(second);

            // a track removed from the library while the application was closed is simply gone from the queue
            f.library.removeTracks(List.of(songs.get(2).id()));
            PlaybackService third = f.playback();
            third.restoreSavedQueue();
            assertEquals(List.of("Song 1", "Song 2", "Song 1", "Song 4"), queueTitles(third));
            assertEquals(0.0, third.position(), 1e-9);
        }
    }

    // ------------------------------------------------------------------ errors and outside changes
    @Test
    void unplayableFilesAreReportedAndSkipped(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            PlaybackService p = f.playback();
            Files.delete(songs.get(1).path());
            p.playNow(songs, 1);
            assertEquals(1, f.messages.size());
            assertTrue(f.messages.get(0).contains("Song 2") && f.messages.get(0).contains("missing"), f.messages.get(0));
            assertEquals("Song 3", title(p), "playback continues with the next playable track");
            assertTrue(p.isPlaying());
            assertTrue(f.library.track(songs.get(1).id()).orElseThrow().missing(), "the library remembers that the file is gone");

            // a missing successor is not handed to the engine; at the end of the track it is reported and skipped
            p.setRepeat(RepeatMode.ALL);
            p.playNow(songs, 0);
            assertNull(f.engine.queuedNext());
            f.messages.clear();
            f.finishTrack(p);
            assertEquals("Song 3", title(p));
            assertEquals(1, f.messages.size());

            // when nothing in the queue can be played, playback stops instead of spinning
            Files.delete(songs.get(0).path());
            Files.delete(songs.get(2).path());
            f.messages.clear();
            p.playNow(songs, 0);
            assertFalse(p.isPlaying());
            assertEquals(3, f.messages.size());
        }
    }

    @Test
    void followsSettingsAndLibraryChanges(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            f.settings.put(SettingKeys.PLAYBACK_VOLUME, 0.5);
            f.settings.put(SettingKeys.PLAYBACK_REPEAT, "one");
            PlaybackService p = f.playback();
            assertEquals(0.5, p.volume(), 1e-9);
            assertEquals(RepeatMode.ONE, p.repeat());
            assertTrue(f.engine.calls().contains("musicSetVolume"), "the stored volume is applied at start");
            int states[] = {0};
            p.addStateListener(() -> states[0]++);

            p.setVolume(0.9);
            assertEquals(0.9, f.settings.getDouble(SettingKeys.PLAYBACK_VOLUME, 0), 1e-9);
            f.settings.put(SettingKeys.PLAYBACK_VOLUME, 0.25);   // moved in the Settings workspace
            assertEquals(0.25, p.volume(), 1e-9);
            p.setVolume(7);
            assertEquals(1.0, p.volume(), 1e-9);
            assertEquals(1.0f, PlaybackService.faderToGain(1.0), 1e-6f);
            assertEquals(0.0f, PlaybackService.faderToGain(0.0), 1e-6f);
            assertEquals(0.25f, PlaybackService.faderToGain(0.5), 1e-6f);
            f.settings.put(SettingKeys.PLAYBACK_REPEAT, "all");
            assertEquals(RepeatMode.ALL, p.repeat());
            assertTrue(states[0] >= 4);

            int volumeCalls = count(f, "musicSetVolume");
            p.playNow(songs, 0);
            p.resendToEngine();  // a device was opened
            assertEquals(volumeCalls + 1, count(f, "musicSetVolume"));
            assertEquals(songs.get(1).path(), f.engine.queuedNext());

            // edited tags reach the queue; removing the playing track moves on
            f.library.editTags(songs.get(1).id(), new com.bybobylab.library.TrackTags("Edited", "Band", "Album", "", "Rock", 2, 2020));
            assertEquals(List.of("Song 1", "Edited", "Song 3"), queueTitles(p));
            f.library.setFavorite(songs.get(0).id(), true);
            assertEquals(Optional.of(true), p.current().map(Track::favorite));
            f.library.removeTracks(List.of(songs.get(0).id()));
            assertEquals("Edited", title(p));
            assertTrue(p.isPlaying());
            assertEquals(List.of("Edited", "Song 3"), queueTitles(p));
        }
    }

    private static int count(MusicFixture f, String call) { return (int) f.engine.calls().stream().filter(call::equals).count(); }
}
