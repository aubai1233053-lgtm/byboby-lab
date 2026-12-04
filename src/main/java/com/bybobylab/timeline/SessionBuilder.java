package com.bybobylab.timeline;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import java.nio.file.Path;

/**
 * Translates a project into the session description the audio engine plays and renders (ENGINE_API.md,
 * section 6): absolute file paths, times in seconds, linear gains, one entry per project track in project
 * order - so engine track index {@code i} is {@code project.tracks.get(i)}, which the mixer and the track
 * meters rely on. Inactive takes are left out; an enabled insert rig is included in the engine's own layout.
 */
public final class SessionBuilder {
    private SessionBuilder() {}

    /** Engine limits for linear gains. */
    public static final double MAX_TRACK_GAIN = 4.0, MAX_CLIP_GAIN = 8.0;

    public static String json(Project project, EngineDescription description) { return build(project, description).toString(); }

    public static ObjectNode build(Project project, EngineDescription description) {
        ObjectNode root = Json.object();
        ArrayNode tracks = root.putArray("tracks");
        int limit = description == null ? Integer.MAX_VALUE : description.maxTracks();
        for (Track t : project.tracks) {
            if (tracks.size() >= limit) break;
            ObjectNode track = tracks.addObject();
            track.put("gain", Math.min(MAX_TRACK_GAIN, linear(t.gainDb)));
            track.put("pan", Math.max(-1.0, Math.min(1.0, t.pan)));
            track.put("mute", t.mute);
            track.put("solo", t.solo);
            if (t.hasActiveRig() && description != null) {
                RigModel rig = t.rig.copy();
                rig.normalise(description);
                track.set("rig", rig.toEngineNode(description));
            } else {
                track.putNull("rig");
            }
            ArrayNode clips = track.putArray("clips");
            for (Clip c : t.clips) {
                if (c.muted) continue;
                Path file = project.resolve(c.file);
                if (file == null) continue;
                ObjectNode clip = clips.addObject();
                clip.put("file", file.toString());
                clip.put("start", c.start);
                clip.put("offset", c.offset);
                clip.put("length", c.length);
                clip.put("gain", Math.min(MAX_CLIP_GAIN, linear(c.gainDb)));
                clip.put("fadeIn", c.fadeIn);
                clip.put("fadeOut", c.fadeOut);
            }
        }
        return root;
    }

    /** dB to linear gain; -80 dB and below is silence. */
    public static double linear(double db) { return db <= -79.5 ? 0.0 : Math.pow(10.0, db / 20.0); }

    /** Linear gain to dB, floored at -80. */
    public static double decibels(double linear) { return linear <= 1.0e-4 ? -80.0 : 20.0 * Math.log10(linear); }
}
