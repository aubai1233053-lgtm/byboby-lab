package com.bybobylab.playback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.library.Track;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The queue rules on their own: order, shuffle, repeat modes and editing. */
class PlayQueueTest {

    private static Track track(int n) {
        return new Track(n, Path.of("t" + n + ".wav"), "T" + n, "Artist", "Album", "", n, 0, 100, false, "", "", 0, 0, 0, false);
    }

    private static List<Track> tracks(int count) {
        List<Track> list = new ArrayList<>();
        for (int i = 1; i <= count; i++) list.add(track(i));
        return list;
    }

    private static List<String> titles(PlayQueue q) { return q.tracks().stream().map(Track::title).toList(); }

    private static String current(PlayQueue q) { return q.current().map(e -> e.track().title()).orElse("-"); }

    @Test
    void walksForwardAndBackwardWithoutRepeat() {
        PlayQueue q = new PlayQueue();
        assertEquals(-1, q.peekNext(true));
        assertEquals(-1, q.peekPrevious());
        q.set(tracks(3), 1);
        assertEquals("T2", current(q));
        assertEquals(2, q.peekNext(false));
        assertEquals(0, q.peekPrevious());
        q.setCurrent(2);
        assertEquals(-1, q.peekNext(false), "the queue ends after its last entry");
        assertEquals(-1, q.peekNext(true));
        q.setCurrent(0);
        assertEquals(-1, q.peekPrevious());
        q.set(tracks(3), 99);
        assertEquals("T3", current(q), "the start index is clamped");
    }

    @Test
    void repeatAllWrapsAndRepeatOneStaysUnlessSkippedManually() {
        PlayQueue q = new PlayQueue();
        q.set(tracks(3), 2);
        q.setRepeat(RepeatMode.ALL);
        assertEquals(0, q.peekNext(false));
        assertEquals(0, q.peekNext(true));
        q.setCurrent(0);
        assertEquals(2, q.peekPrevious());

        q.setRepeat(RepeatMode.ONE);
        q.setCurrent(1);
        assertEquals(1, q.peekNext(false), "a track that ends by itself is repeated");
        assertEquals(2, q.peekNext(true), "the user's next leaves the repeated track");
        q.setCurrent(2);
        assertEquals(0, q.peekNext(true));
        assertEquals(RepeatMode.OFF, RepeatMode.fromSetting("nonsense"));
        assertEquals(RepeatMode.ONE, RepeatMode.fromSetting(" ONE "));
        assertEquals(RepeatMode.ALL, RepeatMode.OFF.next());
        assertEquals(RepeatMode.OFF, RepeatMode.ONE.next());
        assertEquals("all", RepeatMode.ALL.settingValue());
    }

    @Test
    void shuffleKeepsTheCurrentTrackFirstAndCanBeUndone() {
        PlayQueue q = new PlayQueue(new Random(42));
        q.set(tracks(20), 7);
        List<String> ordered = titles(q);
        q.setShuffle(true);
        assertEquals("T8", current(q));
        assertEquals(0, q.currentIndex());
        assertEquals(20, q.size());
        assertNotEquals(ordered, titles(q));
        assertEquals(ordered, titles(q).stream().sorted((a, b) -> Integer.compare(Integer.parseInt(a.substring(1)), Integer.parseInt(b.substring(1)))).toList());

        // play a few shuffled tracks, queue something, then switch shuffle off: original order, same current track
        q.setCurrent(5);
        String playing = current(q);
        q.append(List.of(track(99)));
        q.setShuffle(false);
        List<String> expected = new ArrayList<>(ordered);
        expected.add("T99");
        assertEquals(expected, titles(q));
        assertEquals(playing, current(q));

        // a new queue set while shuffle is on starts with the chosen track and contains everything once
        q.setShuffle(true);
        q.set(tracks(10), 3);
        assertEquals("T4", current(q));
        assertEquals(0, q.currentIndex());
        assertEquals(10, titles(q).stream().distinct().count());
        // a restored queue is taken as it is
        q.restore(tracks(4), 2);
        assertEquals(List.of("T1", "T2", "T3", "T4"), titles(q));
        assertEquals("T3", current(q));
        q.setShuffle(false);
        assertEquals(List.of("T1", "T2", "T3", "T4"), titles(q));
    }

    @Test
    void playNextAppendRemoveMoveAndClear() {
        PlayQueue q = new PlayQueue();
        q.set(tracks(4), 1);
        q.insertNext(List.of(track(10), track(11)));
        assertEquals(List.of("T1", "T2", "T10", "T11", "T3", "T4"), titles(q));
        q.append(List.of(track(20)));
        assertEquals("T20", titles(q).get(6));
        assertEquals("T2", current(q));

        assertEquals("T1", q.remove(0).orElseThrow().track().title());   // before the current entry
        assertEquals("T2", current(q));
        assertEquals(0, q.currentIndex());
        q.remove(0);                                                     // the current entry itself: the next one takes over
        assertEquals("T10", current(q));
        assertTrue(q.remove(42).isEmpty());

        assertEquals(List.of("T10", "T11", "T3", "T4", "T20"), titles(q));
        assertTrue(q.move(0, 3));                                        // moving the current entry keeps it current
        assertEquals(List.of("T11", "T3", "T4", "T10", "T20"), titles(q));
        assertEquals("T10", current(q));
        assertTrue(q.move(4, 0));
        assertEquals("T10", current(q));
        assertEquals(4, q.currentIndex());
        assertFalse(q.move(2, 2));
        assertFalse(q.move(9, 0));

        q.setCurrent(4);
        q.remove(4);                                                     // removing the last, current entry
        assertEquals(3, q.currentIndex());

        long id = q.current().orElseThrow().id();
        assertEquals(3, q.indexOf(id));
        q.clear(true);
        assertEquals(1, q.size());
        assertEquals(id, q.current().orElseThrow().id());
        q.clear(false);
        assertTrue(q.isEmpty());
        assertEquals(-1, q.currentIndex());
    }

    @Test
    void refreshUpdatesChangedTracksAndDropsRemovedOnes() {
        PlayQueue q = new PlayQueue();
        q.set(tracks(4), 2);
        Track renamed = new Track(2, Path.of("t2.wav"), "Renamed", "Artist", "Album", "", 2, 0, 100, true, "", "", 0, 3, 0, false);
        boolean currentRemoved = q.refresh(id -> id == 1 ? null : id == 2 ? renamed : track((int) id));
        assertFalse(currentRemoved);
        assertEquals(List.of("Renamed", "T3", "T4"), titles(q));
        assertEquals("T3", current(q));
        assertTrue(q.refresh(id -> id == 3 ? null : id == 2 ? renamed : track((int) id)));
        assertEquals("T4", current(q), "the entry after a removed current entry becomes current");
    }
}
