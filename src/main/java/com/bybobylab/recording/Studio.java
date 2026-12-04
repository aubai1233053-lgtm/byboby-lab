package com.bybobylab.recording;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.RecordResult;
import com.bybobylab.audio.AudioTypes.RecordStartResult;
import com.bybobylab.audio.AudioTypes.SessionLoadResult;
import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.mixer.MixerService;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.RecordingService.Plan;
import com.bybobylab.recording.RecordingService.PunchRange;
import com.bybobylab.recording.RecordingService.RecordingException;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.SessionBuilder;
import com.bybobylab.timeline.TimeGrid;
import com.bybobylab.timeline.Timeline;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The recording studio behind the RECORDING workspace: it connects the open project to the audio engine.
 *
 * <ul>
 *   <li>Wraps the current project in a {@link Timeline} and keeps the engine's session in step with it:
 *       structural edits re-send the whole session ({@code sessionLoad} on the audio-control thread,
 *       coalesced so that a drag does not flood the engine), loop and tempo changes go straight through, and
 *       everything is sent again whenever the audio device (re)starts.</li>
 *   <li>Transport: play / pause / stop / seek on the session.</li>
 *   <li>Recording: the start / stop sequence around {@link RecordingService}, with an autosave before and
 *       after every take.</li>
 *   <li>Saving and periodic autosave of the open project.</li>
 * </ul>
 *
 * <p><b>Threads.</b> The project model is edited on one thread - the JavaFX thread in the application, the
 * test thread in tests. Methods of this class are called on that thread; results of background work are
 * brought back to it through the {@linkplain #setModelExecutor model executor}. Engine and file work runs
 * on the application's worker threads.
 */
public final class Studio implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Studio.class.getName());
    private static final String EMPTY_SESSION = "{\"tracks\":[]}";

    public enum RecordState { IDLE, STARTING, RECORDING, STOPPING }

    /** The timeline was replaced because another project was opened or closed ({@code timeline} may be null). Published on the model thread. */
    public record TimelineReplaced(Timeline timeline) {}

    /** The engine could not load part of the session (for example a missing audio file). */
    public record SessionWarning(String message) {}

    public record RecordStateChanged(RecordState state) {}

    /** A recording could not be finished or placed; the message explains what happened and where the audio is. */
    public record RecordingFailed(String message) {}

    /** A take was recorded and placed. {@code clips} is empty when nothing audible was captured. */
    public record Recorded(List<Clip> clips, Plan plan, RecordResult result) {}

    private final AudioEngine engine;
    private final SettingsService settings;
    private final EventBus events;
    private final AppExecutors executors;
    private final ProjectService projects;
    private final MixerService mixer;
    private final RecordingService recorder;
    private final List<Runnable> subscriptions = new ArrayList<>();
    private final AtomicBoolean sendScheduled = new AtomicBoolean();

    private volatile Executor modelExecutor = Runnable::run;
    private volatile long coalesceMillis = 120;
    private volatile Timeline timeline;
    private volatile RecordState recordState = RecordState.IDLE;
    private volatile Plan activePlan;
    private volatile boolean punchEnabled;
    private volatile boolean sessionOwner = true;
    private Runnable timelineSubscription = () -> {}, mixerSubscription = () -> {};
    private String lastSentJson = "";
    private String lastWarning = "";
    private double playStartPosition;
    private ScheduledFuture<?> autosaveTask;

    public Studio(AudioEngine engine, AudioDeviceService devices, SettingsService settings, EventBus events, AppExecutors executors,
                  ProjectService projects, MixerService mixer) {
        this.engine = engine;
        this.settings = settings;
        this.events = events;
        this.executors = executors;
        this.projects = projects;
        this.mixer = mixer;
        this.recorder = new RecordingService(engine, settings, devices::status);
        subscriptions.add(events.subscribe(ProjectService.CurrentChanged.class, e -> onModel(() -> attach(e.project()))));
        subscriptions.add(events.subscribe(ProjectService.ContentChanged.class, e -> onModel(() -> {
            Timeline tl = timeline;
            if (tl != null && tl.project() == e.project()) tl.notifyExternalChange();
        })));
        subscriptions.add(events.subscribe(AudioDeviceService.EngineStarted.class, e -> onModel(this::resendEverything)));
        projects.current().ifPresent(this::attach);
    }

    /**
     * Sets how work is handed to the thread that edits the project. The default runs it directly (tests); the
     * user interface installs a JavaFX-thread executor.
     */
    public void setModelExecutor(Executor executor) { modelExecutor = executor == null ? Runnable::run : executor; }

    /** Delay used to collapse bursts of structural edits into one session load (0 = send immediately). */
    public void setCoalesceMillis(long millis) { coalesceMillis = Math.max(0, millis); }

    private void onModel(Runnable work) { modelExecutor.execute(work); }

    /**
     * Says whether the engine's session player currently belongs to the studio. The engine has a single
     * session player, which the PRACTICE workspace borrows to replay takes; the RECORDING workspace therefore
     * claims it when it is shown and releases it when it is hidden. Claiming always loads the project's
     * session, tempo and loop again (whatever was loaded meanwhile is replaced); while released, nothing is
     * sent to the engine and edits are simply picked up by the next claim.
     */
    public void setSessionOwner(boolean owner) {
        sessionOwner = owner;
        if (owner) {
            sendSession(true);
            applyTransport();
        }
    }

    public boolean sessionOwner() { return sessionOwner; }

    /** Loads the project's session into the engine again even if it has not changed, together with tempo and loop. */
    public CompletableFuture<SessionLoadResult> resendSession() {
        CompletableFuture<SessionLoadResult> sent = sendSession(true);
        applyTransport();
        return sent;
    }

    // ------------------------------------------------------------------ project / timeline
    /** The timeline of the open project, or null when no project is open. */
    public Timeline timeline() { return timeline; }

    public Optional<Project> project() {
        Timeline tl = timeline;
        return tl == null ? Optional.empty() : Optional.of(tl.project());
    }

    public RecordingService recorder() { return recorder; }

    public SettingsService settings() { return settings; }

    private void attach(Project project) {
        Timeline old = timeline;
        if (old != null && old.project() == project) {  // same project again (renamed): nothing to rebuild
            events.publish(new TimelineReplaced(old));
            return;
        }
        timelineSubscription.run();
        mixerSubscription.run();
        Timeline next = project == null ? null : new Timeline(project, engine.description().maxTracks());
        timeline = next;
        if (next != null) {
            timelineSubscription = next.addListener(this::onTimelineEvent);
            mixerSubscription = mixer.bind(next);
        } else {
            timelineSubscription = () -> {};
            mixerSubscription = () -> {};
        }
        if (sessionOwner) {
            engine.sessionStop();
            engine.sessionSeek(0);
        }
        lastWarning = "";
        sendSessionNow();
        applyTransport();
        events.publish(new TimelineReplaced(next));
    }

    private void onTimelineEvent(Timeline.Event e) {
        switch (e.change()) {
            case STRUCTURE -> requestSessionSend();
            case RESTORED -> {
                requestSessionSend();
                applyTransport();
            }
            case LOOP -> applyLoop();
            case TEMPO -> applyTempo();
            default -> { }  // MIX is forwarded by the mixer service; META and SELECTION do not concern the engine
        }
    }

    // ------------------------------------------------------------------ engine synchronisation
    /** Sends the session after a short delay, merging further requests that arrive meanwhile. */
    public void requestSessionSend() {
        if (coalesceMillis <= 0) {
            sendSessionNow();
            return;
        }
        if (!sendScheduled.compareAndSet(false, true)) return;
        try {
            executors.scheduler().schedule(() -> onModel(() -> {
                sendScheduled.set(false);
                sendSessionNow();
            }), coalesceMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            sendScheduled.set(false);  // shutting down
        }
    }

    /**
     * Builds the session from the project as it is now and loads it into the engine on the audio-control
     * thread. Nothing is sent when the session has not changed since the last load.
     */
    public CompletableFuture<SessionLoadResult> sendSessionNow() { return sendSession(false); }

    private CompletableFuture<SessionLoadResult> sendSession(boolean force) {
        if (!sessionOwner) {
            lastSentJson = "";  // whatever the engine holds now is not ours: send again when the session is claimed
            return CompletableFuture.completedFuture(new SessionLoadResult(true, "", "", 0));
        }
        Timeline tl = timeline;
        String json = tl == null ? EMPTY_SESSION : SessionBuilder.json(tl.project(), engine.description());
        if (!force && json.equals(lastSentJson)) return CompletableFuture.completedFuture(new SessionLoadResult(true, "", "", engine.sessionState().length()));
        lastSentJson = json;
        return executors.onAudioControl(() -> engine.sessionLoad(json)).whenComplete((result, error) -> {
            String warning = error != null ? String.valueOf(error.getMessage()) : !result.ok() ? result.error() : result.warnings();
            if (warning == null) warning = "";
            if (!warning.isBlank() && !warning.equals(lastWarning)) events.publish(new SessionWarning(warning));
            lastWarning = warning;
        });
    }

    /** Sends tempo and loop region to the engine. */
    public void applyTransport() {
        applyTempo();
        applyLoop();
    }

    private void applyTempo() {
        Timeline tl = timeline;
        if (tl != null && sessionOwner) engine.setTempo((float) tl.project().tempo);
    }

    private void applyLoop() {
        if (!sessionOwner) return;
        Timeline tl = timeline;
        if (tl == null) engine.sessionSetLoop(false, 0, 0);
        else engine.sessionSetLoop(tl.project().loop.active(), tl.project().loop.start, tl.project().loop.end);
    }

    /** After the audio device (re)started the engine only knows what it is told again. */
    private void resendEverything() {
        if (!sessionOwner) return;
        sendSession(true);
        applyTransport();
        engine.setMetronome(false, timeline == null ? 4 : timeline.project().beatsPerBar, recorder.metronomeDb());
    }

    // ------------------------------------------------------------------ transport
    public SessionState state() { return engine.sessionState(); }

    public double position() { return engine.sessionState().position(); }

    public void play() {
        if (recordState != RecordState.IDLE || timeline == null) return;
        playStartPosition = engine.sessionState().position();
        engine.sessionPlay();
    }

    /** Stops where the playhead is. Ends a recording in progress. */
    public void pause() {
        if (recordState == RecordState.RECORDING) stopRecording();
        else if (recordState == RecordState.IDLE) engine.sessionStop();
    }

    /**
     * Stops and returns the playhead to where playback started; pressed again while stopped it goes to the
     * beginning. Ends a recording in progress (the playhead then stays at the end of the take).
     */
    public void stop() {
        if (recordState == RecordState.RECORDING) {
            stopRecording();
            return;
        }
        if (recordState != RecordState.IDLE) return;
        boolean wasPlaying = engine.sessionState().playing();
        engine.sessionStop();
        engine.sessionSeek(wasPlaying ? playStartPosition : 0.0);
    }

    public void seek(double seconds) {
        if (recordState != RecordState.IDLE) return;
        engine.sessionSeek(Math.max(0.0, seconds));
    }

    public void goToStart() { seek(0.0); }

    public void goToEnd() {
        Timeline tl = timeline;
        seek(tl == null ? 0.0 : tl.length());
    }

    /** Moves the playhead to the nearest clip edge (or loop boundary) before it, or to the start. */
    public void previousEdge() {
        double pos = position() - 0.02, best = 0.0;
        for (double edge : edges()) if (edge < pos) best = Math.max(best, edge);
        seek(best);
    }

    /** Moves the playhead to the nearest clip edge (or loop boundary) after it, or to the end. */
    public void nextEdge() {
        double pos = position() + 0.02;
        for (double edge : edges()) {
            if (edge > pos) {
                seek(edge);
                return;
            }
        }
        goToEnd();
    }

    private TreeSet<Double> edges() {
        TreeSet<Double> edges = new TreeSet<>();
        Timeline tl = timeline;
        if (tl == null) return edges;
        for (Track t : tl.project().tracks) {
            for (Clip c : t.clips) {
                if (c.muted) continue;
                edges.add(c.start);
                edges.add(c.end());
            }
        }
        if (tl.project().loop.valid()) {
            edges.add(tl.project().loop.start);
            edges.add(tl.project().loop.end);
        }
        return edges;
    }

    // ------------------------------------------------------------------ recording
    public RecordState recordState() { return recordState; }

    /** The plan of the recording in progress, or null. */
    public Plan activePlan() { return activePlan; }

    public boolean punchEnabled() { return punchEnabled; }

    /** With punch on, a recording captures only the selected time range. */
    public void setPunchEnabled(boolean enabled) { punchEnabled = enabled; }

    private void setRecordState(RecordState state) {
        recordState = state;
        events.publish(new RecordStateChanged(state));
    }

    /**
     * Starts recording on the armed track: autosaves, makes sure the engine has the current session, tempo
     * and loop, switches the metronome on if wanted and asks the engine to record (after the count-in, with
     * the transport). With punch enabled and the playhead not before the punch-in point, playback starts one
     * bar earlier so there is something to play along to.
     *
     * <p>The future fails with a {@link RecordingException} whose message explains why recording is impossible.
     */
    public CompletableFuture<Plan> startRecording() {
        if (recordState != RecordState.IDLE) return CompletableFuture.failedFuture(new RecordingException("A recording is already in progress."));
        Timeline tl = timeline;
        final Plan plan;
        try {
            PunchRange punch = null;
            if (punchEnabled) {
                if (tl == null || !tl.selection().hasRange()) {
                    throw new RecordingException("Punch recording needs a time selection: drag across the part of the timeline you want to record, or switch Punch off.");
                }
                punch = new PunchRange(tl.selection().rangeStart(), tl.selection().rangeEnd());
            }
            plan = recorder.plan(tl == null ? null : tl.project(), punch);
        } catch (RecordingException e) {
            return CompletableFuture.failedFuture(e);
        }
        setRecordState(RecordState.STARTING);
        autosaveNow();  // whatever happens during the take, the project as it was is safe
        Project project = tl.project();
        String json = SessionBuilder.json(project, engine.description());
        boolean reload = !json.equals(lastSentJson);
        lastSentJson = json;
        float tempo = (float) project.tempo;
        boolean loop = project.loop.active();
        double loopStart = project.loop.start, loopEnd = project.loop.end;
        double position = engine.sessionState().position();
        double preRoll = new TimeGrid(project.tempo, project.beatsPerBar).secondsPerBar();
        boolean metronome = recorder.metronome();
        float metronomeDb = recorder.metronomeDb();
        CompletableFuture<Plan> out = new CompletableFuture<>();
        executors.onAudioControl(() -> {
            if (reload) engine.sessionLoad(json);
            engine.setTempo(tempo);
            engine.sessionSetLoop(loop, loopStart, loopEnd);
            if (plan.punch() && position > plan.request().punchIn() - 0.05) engine.sessionSeek(Math.max(0.0, plan.request().punchIn() - preRoll));
            engine.setMetronome(metronome, plan.beatsPerBar(), metronomeDb);
            RecordStartResult r = engine.recordStart(plan.request());
            if (!r.ok()) engine.setMetronome(false, plan.beatsPerBar(), metronomeDb);
            return r;
        }).whenComplete((r, error) -> onModel(() -> {
            if (error != null || !r.ok()) {
                setRecordState(RecordState.IDLE);
                out.completeExceptionally(new RecordingException(error != null ? "Recording could not be started: " + error.getMessage() : r.error()));
            } else {
                activePlan = plan;
                setRecordState(RecordState.RECORDING);
                out.complete(plan);
            }
        }));
        return out;
    }

    /**
     * Stops the recording in progress, places the take(s) on the timeline and autosaves. The future yields
     * the new clips (empty when nothing audible was captured) or fails with a {@link RecordingException};
     * recorded files are never deleted because of a failure.
     */
    public CompletableFuture<List<Clip>> stopRecording() {
        Plan plan = activePlan;
        if (recordState != RecordState.RECORDING || plan == null) return CompletableFuture.completedFuture(List.of());
        setRecordState(RecordState.STOPPING);
        float metronomeDb = recorder.metronomeDb();
        CompletableFuture<List<Clip>> out = new CompletableFuture<>();
        executors.onAudioControl(() -> {
            RecordResult r = engine.recordStop();
            engine.setMetronome(false, plan.beatsPerBar(), metronomeDb);
            return r;
        }).whenComplete((result, error) -> onModel(() -> {
            activePlan = null;
            setRecordState(RecordState.IDLE);
            try {
                if (error != null) {
                    throw new RecordingException("Stopping the recording failed: " + error.getMessage() + " Whatever was captured is kept in " + plan.audioPath().getParent() + ".");
                }
                Timeline tl = timeline;
                if (tl == null || tl.project().folder() == null || !plan.audioPath().startsWith(tl.project().folder())) {
                    throw new RecordingException("The project was closed while recording. The take was saved as " + plan.audioPath() + " but is not on a track.");
                }
                List<Clip> clips = recorder.place(tl, plan, result);
                autosaveNow();
                events.publish(new Recorded(clips, plan, result));
                out.complete(clips);
            } catch (RuntimeException e) {
                events.publish(new RecordingFailed(e.getMessage() == null ? e.toString() : e.getMessage()));
                out.completeExceptionally(e);
            }
        }));
        return out;
    }

    // ------------------------------------------------------------------ saving
    /** Saves the open project: the model is captured now, written in the background. Fails with a {@code ProjectException}. */
    public CompletableFuture<Void> save() {
        Timeline tl = timeline;
        if (tl == null) return CompletableFuture.completedFuture(null);
        Project project = tl.project();
        final ProjectService.Snapshot snapshot;
        try {
            snapshot = projects.snapshot(project);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        CompletableFuture<Void> out = new CompletableFuture<>();
        executors.onIo(() -> {
            projects.write(snapshot);
            return null;
        }).whenComplete((ok, error) -> onModel(() -> {
            if (error != null) {
                out.completeExceptionally(error);
            } else {
                project.markSaved(snapshot.changeCount());
                out.complete(null);
            }
        }));
        return out;
    }

    /** Writes the autosave file if the open project has changes that are not on disk. Yields whether something was written. */
    public CompletableFuture<Boolean> autosaveNow() {
        Timeline tl = timeline;
        if (tl == null) return CompletableFuture.completedFuture(false);
        Project project = tl.project();
        if (project.folder() == null || !project.needsAutosave()) return CompletableFuture.completedFuture(false);
        final ProjectService.Snapshot snapshot;
        try {
            snapshot = projects.snapshot(project);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        project.markAutosaved(snapshot.changeCount());  // optimistic: reverted below if the write fails
        return executors.onIo(() -> {
            try {
                projects.writeAutosave(snapshot);
                return true;
            } catch (RuntimeException e) {
                onModel(() -> project.markAutosaved(-1));
                throw e;
            }
        });
    }

    /** Starts autosaving the open project every {@code seconds} while it is dirty. */
    public synchronized void startAutosave(long seconds) {
        if (autosaveTask != null) autosaveTask.cancel(false);
        long period = Math.max(1, seconds);
        autosaveTask = executors.scheduler().scheduleWithFixedDelay(() -> onModel(() -> {
            if (recordState == RecordState.IDLE) autosaveNow();
        }), period, period, TimeUnit.SECONDS);
    }

    /**
     * Shuts the studio down: a recording in progress is stopped and placed, and unsaved changes are written to
     * the autosave file (synchronously), so that they are offered for recovery at the next start.
     */
    @Override
    public synchronized void close() {
        if (autosaveTask != null) autosaveTask.cancel(false);
        for (Runnable unsubscribe : subscriptions) unsubscribe.run();
        subscriptions.clear();
        timelineSubscription.run();
        mixerSubscription.run();
        Timeline tl = timeline;
        Plan plan = activePlan;
        try {
            if (plan != null && tl != null) {
                RecordResult result = engine.recordStop();
                engine.setMetronome(false, plan.beatsPerBar(), recorder.metronomeDb());
                activePlan = null;
                recordState = RecordState.IDLE;
                recorder.place(tl, plan, result);
            }
            engine.sessionStop();
            if (tl != null) projects.autosave(tl.project());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "The studio could not be shut down cleanly", e);
        }
    }
}
