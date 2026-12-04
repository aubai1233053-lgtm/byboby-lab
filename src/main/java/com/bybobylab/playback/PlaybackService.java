package com.bybobylab.playback;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.MusicOpenResult;
import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.library.LibraryService;
import com.bybobylab.library.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The music player: a play queue on top of the audio engine's music path.
 *
 * <p><b>How it is driven.</b> Commands ({@link #playNow}, {@link #next}, {@link #seek} ...) may come from any
 * thread and return immediately; opening files happens on the engine executor. The service itself has no
 * timer: whoever owns the display clock calls {@link #tick(MusicState)} with a fresh engine snapshot about
 * thirty times a second (the user interface does this from {@code UiClock.onFrame}; tests call it directly).
 * {@code tick} is where gapless hand-overs, the end of a track, the playback position and the play history
 * are followed.
 *
 * <p><b>Gapless playback.</b> While a track is loaded, the entry that will follow it is handed to the engine
 * with {@code musicQueueNext}; when the engine crosses into it, {@code MusicState.serial} increases and the
 * queue advances. A serial change or the {@code ENDED} state are the <em>only</em> signs of a track change:
 * position jumps (seeks, loops set directly on the engine) and playback that runs slower or faster than real
 * time (speed changes) are simply followed. With gapless playback switched off - or when no next track could
 * be prepared in time - the next track is opened when the engine reports {@code ENDED}.
 *
 * <p><b>No output device.</b> Starting playback while no output device is running does not fail silently:
 * the track is still loaded (paused) and every message listener is told why nothing can be heard.
 *
 * <p>Shuffle, repeat, gapless and volume are read from and written to the settings, and follow changes made
 * elsewhere (the Settings workspace). The queue and position are saved continuously and can be restored
 * with {@link #restoreSavedQueue()}.
 */
public final class PlaybackService {
    private static final Logger LOG = Logger.getLogger(PlaybackService.class.getName());

    /** "Previous" restarts the current track when it has played for longer than this many seconds. */
    public static final double RESTART_THRESHOLD_SECONDS = 3.0;
    /** A play counts once this many seconds - or half the track, whichever is less - have been listened to. */
    public static final double PLAY_THRESHOLD_SECONDS = 30.0;

    private static final double PERSIST_INTERVAL_SECONDS = 5.0;
    private static final double LATE_SWAP_SECONDS = 0.6;

    /** The listening done during one stay on a track. */
    private static final class PlaySession {
        final long trackId;
        double listened;
        double lastPosition;   // position at the previous tick; -1 right after a jump
        boolean recorded;
        volatile long historyRow = -1;

        PlaySession(long trackId, double startPosition) {
            this.trackId = trackId;
            this.lastPosition = startPosition;
        }
    }

    private final AudioEngine engine;
    private final LibraryService library;
    private final HistoryService history;
    private final QueueStore store;
    private final SettingsService settings;
    private final Executor engineExecutor;
    private final Executor storeExecutor;
    private final Supplier<String> outputProblem;
    private final LongSupplier clock;
    private final Runnable settingsSubscription;

    private final Object lock = new Object();
    private final PlayQueue queue = new PlayQueue();
    private final List<Consumer<Optional<Track>>> trackListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> queueListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> messageListeners = new CopyOnWriteArrayList<>();

    // ---- guarded by lock ----
    private boolean loaded;              // the engine holds the current entry's file
    private int pendingOpens;            // musicOpen calls submitted but not finished
    private int openGeneration;          // identifies the most recent open request
    private int queueGeneration;         // identifies the most recent musicQueueNext request
    private int lastSerial;              // engine serial belonging to the loaded track
    private PlayQueue.Entry engineQueued;  // entry handed to the engine as the gapless successor
    private boolean wantPlaying;         // what the user asked for (decides the state once an open completes)
    private boolean playing;
    private boolean endHandled;
    private double position, duration;
    private double lastPersistedPosition;
    private int consecutiveFailures;
    private PlaySession session;
    private double volume;
    private boolean gapless;

    /**
     * @param engineExecutor runs the blocking engine calls (the application's audio-control thread; a direct
     *                       executor in tests). Must execute tasks in submission order
     * @param storeExecutor  runs database writes (history, saved queue); must also preserve order
     * @param outputProblem  returns "" when audio can be heard, otherwise the reason to show to the user
     *                       ("No audio output device is running ...")
     */
    public PlaybackService(AudioEngine engine, LibraryService library, HistoryService history, QueueStore store, SettingsService settings,
                           Executor engineExecutor, Executor storeExecutor, Supplier<String> outputProblem) {
        this(engine, library, history, store, settings, engineExecutor, storeExecutor, outputProblem, System::currentTimeMillis);
    }

    /** As above, with the clock that time-stamps history entries (for tests). */
    public PlaybackService(AudioEngine engine, LibraryService library, HistoryService history, QueueStore store, SettingsService settings,
                           Executor engineExecutor, Executor storeExecutor, Supplier<String> outputProblem, LongSupplier clock) {
        this.engine = engine;
        this.library = library;
        this.history = history;
        this.store = store;
        this.settings = settings;
        this.engineExecutor = engineExecutor;
        this.storeExecutor = storeExecutor;
        this.outputProblem = outputProblem;
        this.clock = clock;
        this.volume = clamp01(settings.getDouble(SettingKeys.PLAYBACK_VOLUME, 0.8));
        this.gapless = settings.getBoolean(SettingKeys.PLAYBACK_GAPLESS, true);
        queue.setShuffle(settings.getBoolean(SettingKeys.PLAYBACK_SHUFFLE, false));
        queue.setRepeat(RepeatMode.fromSetting(settings.getString(SettingKeys.PLAYBACK_REPEAT, "off")));
        this.lastSerial = engine.musicState().serial();
        engine.musicSetVolume(faderToGain(volume));
        settingsSubscription = settings.addListener(this::onSettingChanged);
    }

    // ------------------------------------------------------------------ queries
    public Optional<Track> current() {
        synchronized (lock) {
            return queue.current().map(PlayQueue.Entry::track);
        }
    }

    /** The queue in play order. */
    public List<PlayQueue.Entry> queue() {
        synchronized (lock) {
            return queue.entries();
        }
    }

    /** Index of the current entry in {@link #queue()}, -1 when nothing is current. */
    public int currentIndex() {
        synchronized (lock) {
            return queue.currentIndex();
        }
    }

    public boolean isPlaying() {
        synchronized (lock) {
            return playing;
        }
    }

    /** Position in the current track in seconds, as of the last {@link #tick}. */
    public double position() {
        synchronized (lock) {
            return position;
        }
    }

    /** Length of the current track in seconds (0 when nothing is current or the length is unknown). */
    public double duration() {
        synchronized (lock) {
            return duration;
        }
    }

    public boolean shuffle() {
        synchronized (lock) {
            return queue.shuffle();
        }
    }

    public RepeatMode repeat() {
        synchronized (lock) {
            return queue.repeat();
        }
    }

    public boolean gapless() {
        synchronized (lock) {
            return gapless;
        }
    }

    /** Volume fader position 0..1 (see {@link #setVolume}). */
    public double volume() {
        synchronized (lock) {
            return volume;
        }
    }

    // ------------------------------------------------------------------ listeners
    /**
     * Called when another queue entry becomes the current track (also when a repeated track starts again), and
     * with an empty value when the queue has been emptied. Runs on the thread that caused the change.
     *
     * @return a handle that removes the listener
     */
    public Runnable addTrackListener(Consumer<Optional<Track>> listener) {
        trackListeners.add(listener);
        return () -> trackListeners.remove(listener);
    }

    /** Called when the queue's content, order or current entry changed (including refreshed track data). */
    public Runnable addQueueListener(Runnable listener) {
        queueListeners.add(listener);
        return () -> queueListeners.remove(listener);
    }

    /** Called when playing / paused, shuffle, repeat, gapless or the volume changed. */
    public Runnable addStateListener(Runnable listener) {
        stateListeners.add(listener);
        return () -> stateListeners.remove(listener);
    }

    /** Called with a message the user must see: a file that cannot be played, no output device. */
    public Runnable addMessageListener(Consumer<String> listener) {
        messageListeners.add(listener);
        return () -> messageListeners.remove(listener);
    }

    // ------------------------------------------------------------------ transport
    /**
     * Replaces the queue with {@code tracks} and starts playing the one at {@code startIndex}. Without a
     * running output device the track is loaded paused and the message listeners are told why.
     */
    public void playNow(List<Track> tracks, int startIndex) {
        if (tracks == null || tracks.isEmpty()) return;
        synchronized (lock) {
            queue.set(tracks, startIndex);
            String problem = outputProblem.get();
            openCurrent(problem.isEmpty(), 0);
            persistQueue();
            if (!problem.isEmpty()) message(problem);
        }
    }

    /**
     * Like {@link #playNow}, but the track is only loaded: paused at position 0, ready to be started with
     * {@link #play()}.
     */
    public void cue(List<Track> tracks, int startIndex) {
        if (tracks == null || tracks.isEmpty()) return;
        synchronized (lock) {
            queue.set(tracks, startIndex);
            openCurrent(false, 0);
            persistQueue();
        }
    }

    /** Starts or resumes playback of the current track (the first queue entry when none is current). */
    public void play() {
        synchronized (lock) {
            if (queue.isEmpty()) {
                message("The play queue is empty - choose something to play from the library.");
                return;
            }
            String problem = outputProblem.get();
            if (!problem.isEmpty()) {
                message(problem);
                return;
            }
            if (queue.current().isEmpty()) queue.setCurrent(0);
            wantPlaying = true;
            if (pendingOpens > 0) {
                setPlaying(true);            // the running open starts playback when it completes
            } else if (!loaded) {
                openCurrent(true, position);
            } else {
                engine.musicPlay();
                endHandled = false;
                setPlaying(true);
            }
        }
    }

    public void pause() {
        synchronized (lock) {
            wantPlaying = false;
            if (loaded && pendingOpens == 0) engine.musicPause();
            setPlaying(false);
            persistPosition();
        }
    }

    public void togglePlayPause() {
        if (isPlaying()) pause();
        else play();
    }

    /** Stops playback and returns to the start of the current track. */
    public void stop() {
        synchronized (lock) {
            wantPlaying = false;
            if (loaded && pendingOpens == 0) engine.musicStop();
            position = 0;
            if (session != null) session.lastPosition = -1;
            setPlaying(false);
            persistPosition();
        }
    }

    /** Skips to the next queue entry (wrapping around when repeat is on). Does nothing at the end of the queue. */
    public void next() {
        synchronized (lock) {
            int index = queue.peekNext(true);
            if (index < 0) return;
            queue.setCurrent(index);
            openCurrent(wantPlaying, 0);
            persistPosition();
        }
    }

    /** Restarts the current track when it has played for more than three seconds, otherwise goes to the previous entry. */
    public void previous() {
        synchronized (lock) {
            int index = queue.peekPrevious();
            if (position > RESTART_THRESHOLD_SECONDS || index < 0) {
                seek(0);
                return;
            }
            queue.setCurrent(index);
            openCurrent(wantPlaying, 0);
            persistPosition();
        }
    }

    /** Plays the queue entry at {@code index}. */
    public void jumpTo(int index) {
        synchronized (lock) {
            if (index < 0 || index >= queue.size()) return;
            queue.setCurrent(index);
            String problem = outputProblem.get();
            openCurrent(problem.isEmpty(), 0);
            persistPosition();
            if (!problem.isEmpty()) message(problem);
        }
    }

    public void seek(double seconds) {
        synchronized (lock) {
            if (queue.current().isEmpty()) return;
            double target = Math.max(0, duration > 0 ? Math.min(seconds, duration) : seconds);
            position = target;
            if (session != null) session.lastPosition = -1;  // a jump is not listening time
            if (loaded && pendingOpens == 0) {
                engine.musicSeek(target);
                endHandled = false;
            }
            persistPosition();
        }
    }

    // ------------------------------------------------------------------ volume and modes
    /**
     * Sets the music volume.
     *
     * @param faderPosition0to1 fader position: 0 = silent, 1 = unity gain (0 dB), with a quadratic taper in
     *                          between (0.5 is about -12 dB)
     */
    public void setVolume(double faderPosition0to1) {
        synchronized (lock) {
            double value = clamp01(faderPosition0to1);
            if (value == volume) return;
            volume = value;
            engine.musicSetVolume(faderToGain(value));
            settings.put(SettingKeys.PLAYBACK_VOLUME, value);
            fireState();
        }
    }

    /** Linear engine gain for a fader position (see {@link #setVolume}). */
    public static float faderToGain(double faderPosition) {
        double p = clamp01(faderPosition);
        return (float) (p * p);
    }

    public void setShuffle(boolean on) {
        synchronized (lock) {
            if (queue.shuffle() == on) return;
            queue.setShuffle(on);
            settings.put(SettingKeys.PLAYBACK_SHUFFLE, on);
            syncEngineNext();
            persistQueue();
            fireQueue();
            fireState();
        }
    }

    public void setRepeat(RepeatMode mode) {
        synchronized (lock) {
            RepeatMode value = mode == null ? RepeatMode.OFF : mode;
            if (queue.repeat() == value) return;
            queue.setRepeat(value);
            settings.put(SettingKeys.PLAYBACK_REPEAT, value.settingValue());
            syncEngineNext();
            fireState();
        }
    }

    /** Switches gapless playback on or off (persisted). */
    public void setGapless(boolean on) {
        synchronized (lock) {
            if (gapless == on) return;
            gapless = on;
            settings.put(SettingKeys.PLAYBACK_GAPLESS, on);
            syncEngineNext();
            fireState();
        }
    }

    // ------------------------------------------------------------------ queue editing
    /** Inserts tracks right after the current one. With an empty queue they become the queue (loaded, not started). */
    public void playNext(List<Track> tracks) { enqueue(tracks, true); }

    /** Appends tracks to the end of the queue. With an empty queue they become the queue (loaded, not started). */
    public void addToQueue(List<Track> tracks) { enqueue(tracks, false); }

    private void enqueue(List<Track> tracks, boolean next) {
        if (tracks == null || tracks.isEmpty()) return;
        synchronized (lock) {
            if (queue.isEmpty()) {
                queue.set(tracks, 0);
                openCurrent(false, 0);
            } else {
                if (next) queue.insertNext(tracks);
                else queue.append(tracks);
                syncEngineNext();
                fireQueue();
            }
            persistQueue();
        }
    }

    /** Removes the queue entry at {@code index}. Removing the current entry continues with the one after it. */
    public void removeFromQueue(int index) {
        synchronized (lock) {
            boolean wasCurrent = index == queue.currentIndex();
            boolean wasLast = index == queue.size() - 1;
            if (queue.remove(index).isEmpty()) return;
            if (wasCurrent) afterCurrentRemoved(wasLast);
            else syncEngineNext();
            persistQueue();
            fireQueue();
        }
    }

    /** Moves a queue entry; the current track keeps playing. */
    public void moveInQueue(int from, int to) {
        synchronized (lock) {
            if (!queue.move(from, to)) return;
            syncEngineNext();
            persistQueue();
            fireQueue();
        }
    }

    /** Removes everything from the queue except the current track. */
    public void clearQueue() {
        synchronized (lock) {
            queue.clear(true);
            syncEngineNext();
            persistQueue();
            fireQueue();
        }
    }

    // ------------------------------------------------------------------ the display-rate poll
    /**
     * Follows the engine. Call about thirty times a second with a current {@code engine.musicState()} snapshot.
     */
    public void tick(MusicState s) {
        synchronized (lock) {
            if (!loaded || pendingOpens > 0 || s == null) return;
            if (s.serial() < lastSerial) return;  // snapshot taken before the current track was opened
            if (s.serial() > lastSerial) {
                lastSerial = s.serial();
                // The engine also re-opens the file (new serial, same position) when a device starts with another
                // sample rate; that is not a track change.
                boolean reopenedInPlace = Math.abs(s.position() - position) < 0.3 && position < duration - LATE_SWAP_SECONDS;
                PlayQueue.Entry successor = engineQueued;
                engineQueued = null;
                if (successor != null && !reopenedInPlace) {
                    handOver(successor, s);
                    if (pendingOpens > 0) return;
                } else {
                    syncEngineNext();
                }
            }
            if (s.duration() > 0) duration = s.duration();
            position = s.position();
            trackListening();
            if (playing != s.playing() && !(s.ended() && !endHandled)) setPlaying(s.playing());
            if (s.ended() && !endHandled) {
                endHandled = true;
                advanceAfterEnd();
                return;
            }
            if (Math.abs(position - lastPersistedPosition) >= PERSIST_INTERVAL_SECONDS) persistPosition();
        }
    }

    /** The engine crossed into the track that was queued behind the current one. */
    private void handOver(PlayQueue.Entry successor, MusicState s) {
        closeSession();
        int index = queue.indexOf(successor.id());
        if (index < 0) {  // it was removed from the queue at the last moment: play what the queue says instead
            int next = queue.peekNext(false);
            if (next < 0) {
                finishQueue();
            } else {
                queue.setCurrent(next);
                openCurrent(true, 0);
            }
            return;
        }
        queue.setCurrent(index);
        PlayQueue.Entry now = queue.current().orElseThrow();
        position = s.position();
        duration = s.duration() > 0 ? s.duration() : now.track().durationSeconds();
        endHandled = false;
        session = new PlaySession(now.track().id(), position);
        setPlaying(s.playing());
        fireTrack();
        fireQueue();
        syncEngineNext();
        persistPosition();
    }

    /** The engine reached the end of the file without a prepared successor. */
    private void advanceAfterEnd() {
        closeSession();
        int next = queue.peekNext(false);
        if (next < 0) {
            finishQueue();
            return;
        }
        queue.setCurrent(next);
        openCurrent(true, 0);
        persistPosition();
    }

    /** The queue has played through: go back to its first entry, loaded and paused. */
    private void finishQueue() {
        if (queue.isEmpty()) {
            unload();
            return;
        }
        queue.setCurrent(0);
        openCurrent(false, 0);
        persistPosition();
    }

    private void trackListening() {
        PlaySession current = session;
        if (current == null) return;
        double step = position - current.lastPosition;
        // only forward movement of a plausible size counts: seeks, loop jumps and stalls add nothing
        if (playing && current.lastPosition >= 0 && step > 0 && step <= 2.0) current.listened += step;
        current.lastPosition = position;
        double threshold = duration > 0 ? Math.min(PLAY_THRESHOLD_SECONDS, duration / 2.0) : PLAY_THRESHOLD_SECONDS;
        if (!current.recorded && current.listened >= threshold) {
            current.recorded = true;
            double listened = current.listened;
            long now = clock.getAsLong();
            runStore(() -> current.historyRow = history.recordPlay(current.trackId, now, listened));
        }
    }

    /** Ends the stay on the current track: the recorded play gets its final listening time. */
    private void closeSession() {
        PlaySession finished = session;
        session = null;
        if (finished == null || !finished.recorded) return;
        double listened = finished.listened;
        runStore(() -> {
            if (finished.historyRow >= 0) history.updateListened(finished.historyRow, listened);
        });
    }

    // ------------------------------------------------------------------ opening tracks
    /** Loads the current queue entry into the engine. Call with the lock held. */
    private void openCurrent(boolean autoPlay, double startSeconds) {
        PlayQueue.Entry entry = queue.current().orElse(null);
        if (entry == null) return;
        closeSession();
        int generation = ++openGeneration;
        queueGeneration++;  // a successor request that has not reached the engine yet is obsolete
        engineQueued = null;
        loaded = false;
        endHandled = false;
        wantPlaying = autoPlay;
        position = Math.max(0, startSeconds);
        duration = entry.track().durationSeconds();
        session = new PlaySession(entry.track().id(), position);
        pendingOpens++;
        setPlaying(autoPlay);
        fireTrack();
        fireQueue();
        try {
            engineExecutor.execute(() -> runOpen(entry, generation, autoPlay, Math.max(0, startSeconds)));
        } catch (RejectedExecutionException shuttingDown) {
            pendingOpens--;
            setPlaying(false);
        }
    }

    private void runOpen(PlayQueue.Entry entry, int generation, boolean autoPlay, double startSeconds) {
        synchronized (lock) {
            if (generation != openGeneration) {  // the user has already moved on
                pendingOpens--;
                return;
            }
        }
        int serialBefore = engine.musicState().serial();
        MusicOpenResult result;
        try {
            result = engine.musicOpen(entry.track().path(), autoPlay, startSeconds);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Opening " + entry.track().path() + " failed", e);
            result = new MusicOpenResult(false, String.valueOf(e.getMessage()), 0, 0);
        }
        if (result.ok()) awaitSerialAfter(serialBefore);
        boolean missingFile = !result.ok() && !Files.isRegularFile(entry.track().path());
        synchronized (lock) {
            pendingOpens--;
            lastSerial = engine.musicState().serial();
            if (generation != openGeneration) return;
            if (result.ok()) opened(entry, result, autoPlay);
            else openFailed(entry, result.error(), missingFile, autoPlay);
        }
    }

    /**
     * The engine announces a newly opened file by increasing its serial from its decoder thread, a few
     * milliseconds after {@code musicOpen} returns. Waiting for that here keeps the increase from being mistaken
     * for a gapless hand-over later.
     */
    private void awaitSerialAfter(int serialBefore) {
        long deadline = System.nanoTime() + 1_000_000_000L;
        while (engine.musicState().serial() == serialBefore && System.nanoTime() < deadline) {
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void opened(PlayQueue.Entry entry, MusicOpenResult result, boolean autoPlay) {
        loaded = true;
        consecutiveFailures = 0;
        if (result.seconds() > 0) duration = result.seconds();
        if (wantPlaying != autoPlay) {  // the user pressed play or pause while the file was being opened
            if (wantPlaying) engine.musicPlay();
            else engine.musicPause();
        }
        setPlaying(wantPlaying);
        if (entry.track().missing()) runStore(() -> library.markMissing(entry.track().id(), false));
        syncEngineNext();
        persistPosition();
    }

    private void openFailed(PlayQueue.Entry entry, String error, boolean missingFile, boolean autoPlay) {
        consecutiveFailures++;
        Track track = entry.track();
        if (missingFile) {
            message("\"" + track.title() + "\" cannot be played: the file is missing (" + track.path() + ")");
            runStore(() -> library.markMissing(track.id(), true));
        } else {
            message("\"" + track.title() + "\" cannot be played: " + (error == null || error.isBlank() ? "the file could not be opened" : error));
        }
        int next = autoPlay && consecutiveFailures < queue.size() ? queue.peekNext(true) : -1;
        if (next >= 0 && next != queue.currentIndex()) {  // skip the unplayable entry
            queue.setCurrent(next);
            openCurrent(true, 0);
        } else {
            wantPlaying = false;
            consecutiveFailures = 0;
            setPlaying(false);
        }
    }

    /** Tells the engine which entry follows the current one without a gap (or that none does). Lock held. */
    private void syncEngineNext() {
        if (!loaded || pendingOpens > 0) return;
        PlayQueue.Entry desired = null;
        if (gapless) {
            int next = queue.peekNext(false);
            if (next >= 0) desired = queue.entry(next).orElse(null);
        }
        if (desired == engineQueued || (desired != null && engineQueued != null && desired.id() == engineQueued.id())) return;
        // in the last moments of a track the engine may already be decoding its successor: leave it alone
        if (playing && engineQueued != null && duration > 0 && duration - position < LATE_SWAP_SECONDS) return;
        engineQueued = desired;
        int generation = ++queueGeneration;
        PlayQueue.Entry target = desired;
        try {
            engineExecutor.execute(() -> {
                synchronized (lock) {
                    if (generation != queueGeneration) return;
                }
                boolean playable = target != null && Files.isRegularFile(target.track().path());
                engine.musicQueueNext(playable ? target.track().path() : null);
                if (target != null && !playable) {
                    synchronized (lock) {
                        if (generation == queueGeneration) engineQueued = null;  // ENDED will open it and report the problem
                    }
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            engineQueued = null;
        }
    }

    private void afterCurrentRemoved(boolean wasLast) {
        if (queue.isEmpty()) {
            unload();
        } else {
            boolean continuePlaying = wantPlaying && !(wasLast && queue.repeat() == RepeatMode.OFF);
            if (wasLast) queue.setCurrent(queue.repeat() == RepeatMode.OFF ? queue.size() - 1 : 0);
            openCurrent(continuePlaying, 0);
        }
    }

    /** Nothing is current any more: release the file in the engine. Lock held. */
    private void unload() {
        closeSession();
        openGeneration++;
        queueGeneration++;
        engineQueued = null;
        loaded = false;
        wantPlaying = false;
        position = 0;
        duration = 0;
        setPlaying(false);
        try {
            engineExecutor.execute(engine::musicClose);
        } catch (RejectedExecutionException shuttingDown) {
            LOG.fine("Engine executor closed before the music file could be released");
        }
        fireTrack();
        fireQueue();
    }

    // ------------------------------------------------------------------ outside events
    /**
     * Re-sends what the engine forgets when a device is (re)opened: the music volume and the gapless
     * successor. Call on {@code AudioDeviceService.EngineStarted}.
     */
    public void resendToEngine() {
        synchronized (lock) {
            engine.musicSetVolume(faderToGain(volume));
            engineQueued = null;
            syncEngineNext();
        }
    }

    /**
     * Brings the queued tracks up to date after the library changed (edited tags, favourites, play counts) and
     * drops tracks that were removed from the library - continuing with the next entry when that was the
     * current track.
     */
    public void libraryChanged() {
        synchronized (lock) {
            if (queue.isEmpty()) return;
            int sizeBefore = queue.size();
            int indexBefore = queue.currentIndex();
            boolean currentRemoved = queue.refresh(id -> library.track(id).orElse(null));
            if (currentRemoved) afterCurrentRemoved(indexBefore == sizeBefore - 1);
            else syncEngineNext();
            if (queue.size() != sizeBefore) persistQueue();
            fireQueue();
        }
    }

    /**
     * Loads the queue and position saved by the previous session. The current track is shown at its saved
     * position but not opened in the engine until the user presses play - nothing starts by itself.
     */
    public void restoreSavedQueue() {
        QueueStore.Saved saved = store.load();
        List<Track> tracks = new ArrayList<>();
        int current = -1;
        for (int i = 0; i < saved.trackIds().size(); i++) {
            Optional<Track> track = library.track(saved.trackIds().get(i));
            if (track.isEmpty()) continue;
            if (i == saved.currentIndex()) current = tracks.size();
            tracks.add(track.get());
        }
        if (tracks.isEmpty()) return;
        synchronized (lock) {
            boolean exact = current >= 0;
            queue.restore(tracks, Math.max(0, current));
            loaded = false;
            wantPlaying = false;
            playing = false;
            position = exact ? saved.positionSeconds() : 0;
            duration = queue.current().map(e -> e.track().durationSeconds()).orElse(0.0);
            if (duration > 0 && position >= duration - 1.0) position = 0;  // it had practically finished
            lastPersistedPosition = position;
            session = null;
            fireTrack();
            fireQueue();
        }
    }

    /** Saves the queue and position and stops following the settings. Call once, on shutdown. */
    public void close() {
        settingsSubscription.run();
        synchronized (lock) {
            closeSession();
            persistQueue();  // queued behind any earlier write, so the final state is what remains stored
        }
    }

    private void onSettingChanged(String key, String value) {
        switch (key) {
            case SettingKeys.PLAYBACK_VOLUME -> setVolume(settings.getDouble(SettingKeys.PLAYBACK_VOLUME, 0.8));
            case SettingKeys.PLAYBACK_SHUFFLE -> setShuffle(settings.getBoolean(SettingKeys.PLAYBACK_SHUFFLE, false));
            case SettingKeys.PLAYBACK_REPEAT -> setRepeat(RepeatMode.fromSetting(settings.getString(SettingKeys.PLAYBACK_REPEAT, "off")));
            case SettingKeys.PLAYBACK_GAPLESS -> setGapless(settings.getBoolean(SettingKeys.PLAYBACK_GAPLESS, true));
            default -> { }
        }
    }

    // ------------------------------------------------------------------ persistence and notification helpers
    private void persistQueue() {
        List<Long> ids = queue.tracks().stream().map(Track::id).toList();
        int index = queue.currentIndex();
        double seconds = position;
        lastPersistedPosition = seconds;
        runStore(() -> store.save(ids, index, seconds));
    }

    private void persistPosition() {
        int index = queue.currentIndex();
        double seconds = position;
        lastPersistedPosition = seconds;
        runStore(() -> store.savePosition(index, seconds));
    }

    private void runStore(Runnable work) {
        try {
            storeExecutor.execute(() -> {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Storing playback state failed", e);
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            LOG.fine("Store executor closed; playback state not written");
        }
    }

    private void setPlaying(boolean now) {
        if (playing == now) return;
        playing = now;
        fireState();
    }

    private void fireTrack() {
        Optional<Track> track = queue.current().map(PlayQueue.Entry::track);
        for (Consumer<Optional<Track>> l : trackListeners) safely(() -> l.accept(track));
    }

    private void fireQueue() { for (Runnable l : queueListeners) safely(l); }

    private void fireState() { for (Runnable l : stateListeners) safely(l); }

    private void message(String text) { for (Consumer<String> l : messageListeners) safely(() -> l.accept(text)); }

    private static void safely(Runnable listener) {
        try {
            listener.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "A playback listener failed", e);
        }
    }

    private static double clamp01(double v) { return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0; }
}
