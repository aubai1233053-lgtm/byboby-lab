package com.bybobylab.mixer;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.timeline.SessionBuilder;
import com.bybobylab.timeline.Timeline;

/**
 * The mixer: track volume, pan, mute and solo, and the master output level.
 *
 * <p>Track moves are stored in the project through the {@link Timeline} (so they are saved and can be
 * undone) and sent to the engine at once with {@code sessionSetTrackMix} - the engine smooths them, so
 * dragging a fader never rebuilds the session. Once {@link #bind bound} to a timeline the service forwards
 * <em>every</em> mix change of it, whichever control made it. The master level is the engine's output gain
 * owned by {@link AudioDeviceService} (it is a property of the device setup, not of a project).
 */
public final class MixerService {
    private final AudioEngine engine;
    private final AudioDeviceService devices;

    public MixerService(AudioEngine engine, AudioDeviceService devices) {
        this.engine = engine;
        this.devices = devices;
    }

    /**
     * Starts forwarding the mix changes of a timeline to the engine. Run the returned handle to stop (when
     * another project is opened).
     */
    public Runnable bind(Timeline timeline) {
        return timeline.addListener(e -> {
            if (e.change() == Timeline.Change.MIX && e.trackId() != null) push(timeline.project(), e.trackId());
        });
    }

    /** Sends the current mix of one track to the engine. Does nothing for an unknown track. */
    public void push(Project project, String trackId) {
        int index = project.indexOf(trackId);
        if (index < 0) return;
        Track t = project.tracks.get(index);
        engine.sessionSetTrackMix(index, (float) Math.min(SessionBuilder.MAX_TRACK_GAIN, SessionBuilder.linear(t.gainDb)), (float) t.pan, t.mute, t.solo);
    }

    /** Sends the mix of every track (cheap; used after the engine restarted). */
    public void pushAll(Project project) {
        for (Track t : project.tracks) push(project, t.id);
    }

    public void setGainDb(Timeline timeline, String trackId, double db) { timeline.setTrackGainDb(trackId, db); }

    public void setPan(Timeline timeline, String trackId, double pan) { timeline.setTrackPan(trackId, pan); }

    public void setMute(Timeline timeline, String trackId, boolean mute) { timeline.setTrackMute(trackId, mute); }

    public void setSolo(Timeline timeline, String trackId, boolean solo) { timeline.setTrackSolo(trackId, solo); }

    /** Master output level in dB (persisted with the audio settings). */
    public double masterGainDb() { return devices.outputGainDb(); }

    public void setMasterGainDb(double db) { devices.setOutputGainDb(Math.max(-80.0, Math.min(6.0, db))); }
}
