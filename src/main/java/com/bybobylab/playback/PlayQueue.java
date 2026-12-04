package com.bybobylab.playback;

import com.bybobylab.library.Track;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.LongFunction;

/**
 * The play queue: an ordered list of entries, the entry that is current, and the shuffle / repeat rules
 * that decide what follows it. Pure logic without any audio or persistence, so it can be tested on its own;
 * {@link PlaybackService} owns the one instance and guards it.
 *
 * <p>The list is always in <em>play order</em>: what the user sees in the queue view is what will be played.
 * Switching shuffle on keeps the current entry and shuffles the others behind it; switching it off restores
 * the order the entries had before (entries added in between go to the end). A track may be queued several
 * times - each occurrence is an {@link Entry} with its own id.
 *
 * <p>Not thread-safe.
 */
public final class PlayQueue {

    /** One occurrence of a track in the queue. */
    public record Entry(long id, Track track) {}

    private final List<Entry> items = new ArrayList<>();
    private final Random random;
    private List<Entry> unshuffled;   // the order to return to when shuffle is switched off; null = keep the current order
    private int current = -1;
    private boolean shuffle;
    private RepeatMode repeat = RepeatMode.OFF;
    private long nextId = 1;

    public PlayQueue() { this(new Random()); }

    /** @param random source of the shuffle order (seeded in tests) */
    public PlayQueue(Random random) { this.random = random; }

    // ------------------------------------------------------------------ state
    /** The entries in play order (a copy). */
    public List<Entry> entries() { return List.copyOf(items); }

    public List<Track> tracks() { return items.stream().map(Entry::track).toList(); }

    public int size() { return items.size(); }

    public boolean isEmpty() { return items.isEmpty(); }

    /** Index of the current entry, -1 when there is none. */
    public int currentIndex() { return current; }

    public Optional<Entry> current() { return current >= 0 && current < items.size() ? Optional.of(items.get(current)) : Optional.empty(); }

    public Optional<Entry> entry(int index) { return index >= 0 && index < items.size() ? Optional.of(items.get(index)) : Optional.empty(); }

    /** Position of the entry with the given id, -1 when it is not (or no longer) queued. */
    public int indexOf(long entryId) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).id() == entryId) return i;
        return -1;
    }

    public boolean shuffle() { return shuffle; }

    public RepeatMode repeat() { return repeat; }

    public void setRepeat(RepeatMode mode) { repeat = mode == null ? RepeatMode.OFF : mode; }

    // ------------------------------------------------------------------ replacing the queue
    /**
     * Replaces the queue with {@code tracks} and makes the one at {@code startIndex} current. With shuffle on,
     * that track stays first and the others follow in random order.
     */
    public void set(List<Track> tracks, int startIndex) {
        restore(tracks, startIndex);
        if (shuffle) shuffleBehindCurrent();
    }

    /** Replaces the queue exactly as given, without shuffling (used when a saved queue is loaded). */
    public void restore(List<Track> tracks, int currentIndex) {
        items.clear();
        unshuffled = null;
        for (Track t : tracks) items.add(new Entry(nextId++, t));
        current = items.isEmpty() ? -1 : Math.max(0, Math.min(items.size() - 1, currentIndex));
    }

    /** Switches shuffle on (shuffling everything but the current entry) or off (restoring the earlier order). */
    public void setShuffle(boolean on) {
        if (on == shuffle) return;
        shuffle = on;
        if (on) {
            shuffleBehindCurrent();
        } else if (unshuffled != null) {
            long currentId = current().map(Entry::id).orElse(-1L);
            items.clear();
            items.addAll(unshuffled);
            unshuffled = null;
            current = indexOf(currentId);
        }
    }

    private void shuffleBehindCurrent() {
        unshuffled = new ArrayList<>(items);
        if (items.size() < 2) return;
        Entry playing = current().orElse(null);
        List<Entry> others = new ArrayList<>(items);
        if (playing != null) others.remove(current);
        Collections.shuffle(others, random);
        items.clear();
        if (playing != null) items.add(playing);
        items.addAll(others);
        current = playing != null ? 0 : -1;
    }

    // ------------------------------------------------------------------ navigation
    /**
     * Index of the entry that follows the current one, or -1 when playback ends there.
     *
     * @param manual true for the user's "next" (which leaves a repeated track), false for the natural end of a
     *               track (which honours repeat-one)
     */
    public int peekNext(boolean manual) {
        if (items.isEmpty()) return -1;
        if (current < 0) return 0;
        if (repeat == RepeatMode.ONE && !manual) return current;
        if (current + 1 < items.size()) return current + 1;
        return repeat == RepeatMode.OFF ? -1 : 0;
    }

    /** Index of the entry before the current one (wrapping to the end when repeating), or -1 when there is none. */
    public int peekPrevious() {
        if (items.isEmpty() || current < 0) return -1;
        if (current > 0) return current - 1;
        return repeat != RepeatMode.OFF && items.size() > 1 ? items.size() - 1 : -1;
    }

    /** Makes the entry at {@code index} current. */
    public void setCurrent(int index) {
        if (index >= 0 && index < items.size()) current = index;
    }

    // ------------------------------------------------------------------ editing
    /** Inserts tracks directly after the current entry ("play next"), in the given order. */
    public List<Entry> insertNext(List<Track> tracks) {
        List<Entry> added = wrap(tracks);
        items.addAll(current + 1, added);
        if (unshuffled != null) {
            int at = current >= 0 ? indexIn(unshuffled, items.get(current).id()) + 1 : 0;
            unshuffled.addAll(at, added);
        }
        return added;
    }

    /** Appends tracks to the end of the queue. */
    public List<Entry> append(List<Track> tracks) {
        List<Entry> added = wrap(tracks);
        items.addAll(added);
        if (unshuffled != null) unshuffled.addAll(added);
        return added;
    }

    /**
     * Removes the entry at {@code index}. When it was the current entry, the entry that slid into its place
     * (or the new last entry) becomes current.
     *
     * @return the removed entry, or empty for an invalid index
     */
    public Optional<Entry> remove(int index) {
        if (index < 0 || index >= items.size()) return Optional.empty();
        Entry removed = items.remove(index);
        if (unshuffled != null) unshuffled.removeIf(e -> e.id() == removed.id());
        if (index < current) current--;
        else if (index == current) current = Math.min(current, items.size() - 1);
        return Optional.of(removed);
    }

    /** Moves the entry at {@code from} to position {@code to}; the current entry stays current. */
    public boolean move(int from, int to) {
        if (from < 0 || from >= items.size()) return false;
        int target = Math.max(0, Math.min(items.size() - 1, to));
        if (target == from) return false;
        long currentId = current().map(Entry::id).orElse(-1L);
        items.add(target, items.remove(from));
        current = indexOf(currentId);
        return true;
    }

    /** Empties the queue; with {@code keepCurrent} the current entry remains as its only element. */
    public void clear(boolean keepCurrent) {
        Entry keep = keepCurrent ? current().orElse(null) : null;
        items.clear();
        unshuffled = null;
        current = -1;
        if (keep != null) {
            items.add(keep);
            current = 0;
        }
    }

    /**
     * Brings the queued tracks up to date with the library: entries whose track changed get the new data,
     * entries whose track is gone are removed.
     *
     * @param lookup returns the library's current version of a track id, or null when it was removed
     * @return true when the current entry was removed (another entry, or none, is current now)
     */
    public boolean refresh(LongFunction<Track> lookup) {
        long currentId = current().map(Entry::id).orElse(-1L);
        boolean currentRemoved = false;
        int index = 0;
        while (index < items.size()) {
            Entry e = items.get(index);
            Track fresh = lookup.apply(e.track().id());
            if (fresh == null) {
                boolean wasCurrent = e.id() == currentId;
                remove(index);
                currentRemoved |= wasCurrent;
            } else {
                if (!fresh.equals(e.track())) {
                    Entry updated = new Entry(e.id(), fresh);
                    items.set(index, updated);
                    if (unshuffled != null) {
                        int at = indexIn(unshuffled, e.id());
                        if (at >= 0) unshuffled.set(at, updated);
                    }
                }
                index++;
            }
        }
        return currentRemoved;
    }

    private List<Entry> wrap(List<Track> tracks) {
        List<Entry> entries = new ArrayList<>(tracks.size());
        for (Track t : tracks) entries.add(new Entry(nextId++, t));
        return entries;
    }

    private static int indexIn(List<Entry> list, long entryId) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).id() == entryId) return i;
        return -1;
    }
}
