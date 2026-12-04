package com.bybobylab.timeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.core.Json;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The project as the engine sees it (ENGINE_API.md section 6). */
class SessionBuilderTest {
    private static final EngineDescription D = EngineDescription.bundled();

    @Test
    void convertsTracksClipsGainsAndPaths(@TempDir Path dir) {
        Project p = new Project();
        p.setFolder(dir.resolve("Song"));
        Timeline tl = new Timeline(p);
        Track guitar = tl.addTrack("Guitar");
        Track empty = tl.addTrack("Empty");
        Track bass = tl.addTrack("Bass");
        tl.setTrackGainDb(guitar.id, -6.0);
        tl.setTrackPan(guitar.id, -0.5);
        tl.setTrackSolo(guitar.id, true);
        tl.setTrackGainDb(empty.id, -80.0);
        tl.setTrackMute(bass.id, true);
        tl.setTrackGainDb(bass.id, 12.0);

        Clip c = new Clip();
        c.file = "audio/riff.wav";
        c.start = 2.0;
        c.offset = 0.25;
        c.length = 4.5;
        c.fileDuration = 10.0;
        c.gainDb = 6.0;
        c.fadeIn = 0.1;
        c.fadeOut = 0.3;
        tl.addClip(guitar.id, c);
        Clip take = tl.addTake(c.id, "audio/riff reamp.wav", 12.0, "reamp", Clip.SOURCE_REAMP, "x");  // c becomes inactive
        Path external = dir.resolve("samples").resolve("loop.wav").toAbsolutePath().normalize();
        Clip loud = tl.addClip(bass.id, external.toString(), "loop", 0.0, 3.0);
        tl.setClipGainDb(loud.id, 18.0);

        JsonNode session = Json.parse(SessionBuilder.json(p, D));
        JsonNode tracks = session.path("tracks");
        assertEquals(3, tracks.size(), "one engine track per project track, in order, so that mixer indexes match");

        JsonNode g = tracks.get(0);
        assertEquals(0.5012, g.path("gain").asDouble(), 1e-4, "-6 dB");
        assertEquals(-0.5, g.path("pan").asDouble());
        assertFalse(g.path("mute").asBoolean());
        assertTrue(g.path("solo").asBoolean());
        assertTrue(g.path("rig").isNull());
        assertEquals(1, g.path("clips").size(), "inactive takes are left out");
        JsonNode clip = g.path("clips").get(0);
        Path file = Path.of(clip.path("file").asText());
        assertTrue(file.isAbsolute());
        assertEquals(p.folder().resolve("audio").resolve("riff reamp.wav"), file);
        assertEquals(take.start, clip.path("start").asDouble());
        assertEquals(0.25, clip.path("offset").asDouble());
        assertEquals(4.5, clip.path("length").asDouble());
        assertEquals(1.9953, clip.path("gain").asDouble(), 1e-4, "+6 dB");
        assertEquals(0.1, clip.path("fadeIn").asDouble());
        assertEquals(0.3, clip.path("fadeOut").asDouble());

        assertEquals(0.0, tracks.get(1).path("gain").asDouble(), "-80 dB is silence");
        assertEquals(0, tracks.get(1).path("clips").size());

        JsonNode b = tracks.get(2);
        assertTrue(b.path("mute").asBoolean());
        assertEquals(3.981, b.path("gain").asDouble(), 1e-3, "+12 dB stays inside the engine's limit of 4");
        assertEquals(external.toString(), b.path("clips").get(0).path("file").asText(), "external files keep their absolute path");
        assertEquals(7.943, b.path("clips").get(0).path("gain").asDouble(), 1e-3);
        assertTrue(b.path("clips").get(0).path("gain").asDouble() <= SessionBuilder.MAX_CLIP_GAIN);

        // switching takes changes which file plays
        tl.setActiveTake(c.id);
        assertTrue(SessionBuilder.json(p, D).contains("riff.wav"));
        assertFalse(SessionBuilder.json(p, D).contains("riff reamp.wav"));
    }

    @Test
    void includesAnEnabledInsertRigInTheEngineLayout(@TempDir Path dir) {
        Project p = new Project();
        p.setFolder(dir);
        Timeline tl = new Timeline(p);
        Track t = tl.addTrack("DI");
        RigModel rig = RigModel.defaultRig(D);
        rig.pedals.add(RigModel.newPedal(D, "overdrive"));
        rig.amp.model = "highgain";
        rig.amp.params.put("gain", 99f);  // out of range: the session must still be valid for the engine
        tl.setTrackRig(t.id, rig);

        JsonNode engineRig = Json.parse(SessionBuilder.json(p, D)).path("tracks").get(0).path("rig");
        assertTrue(engineRig.isObject());
        assertEquals("overdrive", engineRig.path("slots").get(0).path("type").asText());
        assertTrue(engineRig.path("slots").get(0).path("params").isArray());
        assertEquals(D.amp().modelIndex("highgain"), engineRig.path("amp").path("model").asInt());
        float maxGain = D.amp().params().get(D.amp().paramIndex("gain")).max();
        assertEquals(maxGain, (float) engineRig.path("amp").path("params").get(D.amp().paramIndex("gain")).asDouble());
        assertTrue(engineRig.path("cab").has("micPosition"));
        assertEquals(99f, t.rig.amp.params.get("gain"), "building the session does not modify the project");

        tl.setTrackRigEnabled(t.id, false);
        assertTrue(Json.parse(SessionBuilder.json(p, D)).path("tracks").get(0).path("rig").isNull(), "a bypassed rig is not sent");
    }

    @Test
    void gainConversionsAndTrackLimit() {
        assertEquals(1.0, SessionBuilder.linear(0.0));
        assertEquals(0.0, SessionBuilder.linear(-80.0));
        assertEquals(0.0, SessionBuilder.linear(-200.0));
        assertEquals(2.0, SessionBuilder.linear(6.0206), 1e-4);
        assertEquals(-6.0206, SessionBuilder.decibels(0.5), 1e-3);
        assertEquals(-80.0, SessionBuilder.decibels(0.0));

        Project p = new Project();
        for (int i = 0; i < D.maxTracks() + 5; i++) p.tracks.add(new Track());
        assertEquals(D.maxTracks(), SessionBuilder.build(p, D).path("tracks").size(), "never more tracks than the engine plays");
        assertEquals("{\"tracks\":[]}", SessionBuilder.json(new Project(), D));
    }
}
