package com.bybobylab.timeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectFormat;
import com.bybobylab.projects.Track;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Every editing operation of the timeline, its invariants, snapping, selection, takes and undo / redo. */
class TimelineTest {
    private Project project;
    private Timeline timeline;
    private Track guitar, bass;
    private final List<Timeline.Event> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        project = new Project();
        timeline = new Timeline(project, 8);
        guitar = timeline.addTrack("Guitar");
        bass = timeline.addTrack("Bass");
        timeline.addListener(events::add);
    }

    /** A clip on a 10 second file that plays seconds 1..5 of it, placed at 2.0. */
    private Clip clip(Track track) {
        Clip c = new Clip();
        c.name = "riff";
        c.file = "audio/riff.wav";
        c.start = 2.0;
        c.offset = 1.0;
        c.length = 4.0;
        c.fileDuration = 10.0;
        return timeline.addClip(track.id, c);
    }

    private static void assertInvariants(Project p) {
        Set<String> ids = new HashSet<>();
        int armed = 0;
        for (Track t : p.tracks) {
            assertTrue(ids.add(t.id), "track ids are unique");
            if (t.armed) armed++;
            assertTrue(t.gainDb >= Timeline.MIN_TRACK_GAIN_DB && t.gainDb <= Timeline.MAX_TRACK_GAIN_DB);
            assertTrue(t.pan >= -1.0 && t.pan <= 1.0);
            for (Clip c : t.clips) {
                assertTrue(ids.add(c.id), "clip ids are unique");
                assertTrue(c.start >= 0.0, "start " + c.start);
                assertTrue(c.offset >= 0.0, "offset " + c.offset);
                assertTrue(c.length >= Timeline.MIN_CLIP_LENGTH - 1e-9, "length " + c.length);
                if (c.fileDuration > 0) assertTrue(c.offset + c.length <= c.fileDuration + 1e-9, "clip reaches beyond its file: " + (c.offset + c.length));
                assertTrue(c.fadeIn >= 0.0 && c.fadeOut >= 0.0 && c.fadeIn + c.fadeOut <= c.length + 1e-9, "fades");
                assertTrue(c.gainDb >= Timeline.MIN_CLIP_GAIN_DB && c.gainDb <= Timeline.MAX_CLIP_GAIN_DB);
                if (c.inTakeGroup()) {
                    assertEquals(1, t.takeGroup(c.takeGroup).stream().filter(x -> !x.muted).count(), "exactly one active take per group");
                } else {
                    assertFalse(c.muted, "only takes of a group can be inactive");
                }
            }
        }
        assertTrue(armed <= 1, "at most one armed track");
        assertTrue(p.loop.start >= 0 && p.loop.end >= p.loop.start);
        assertTrue(!p.loop.enabled || p.loop.valid());
        assertTrue(p.tempo >= Timeline.MIN_TEMPO && p.tempo <= Timeline.MAX_TEMPO);
    }

    // ------------------------------------------------------------------ tracks
    @Test
    void addsRenamesReordersAndDeletesTracks() {
        assertEquals(List.of("Guitar", "Bass"), project.tracks.stream().map(t -> t.name).toList());
        assertNotEquals(guitar.color, bass.color);
        Track unnamed = timeline.addTrack("  ");
        assertEquals("Track 3", unnamed.name);
        assertTrue(timeline.renameTrack(guitar.id, " Lead Guitar "));
        assertEquals("Lead Guitar", guitar.name);
        assertFalse(timeline.renameTrack(guitar.id, "Lead Guitar"));
        assertFalse(timeline.renameTrack(guitar.id, " "));
        assertFalse(timeline.renameTrack("nope", "x"));
        assertTrue(timeline.setTrackColor(bass.id, "#FF7A59"));
        assertEquals("#ff7a59", bass.color);
        assertFalse(timeline.setTrackColor(bass.id, "orange"));

        String guitarId = guitar.id;
        assertTrue(timeline.moveTrack(guitar.id, 2));
        assertEquals(List.of("Bass", "Track 3", "Lead Guitar"), project.tracks.stream().map(t -> t.name).toList());
        assertEquals(guitarId, project.tracks.get(2).id, "ids are stable");
        assertTrue(timeline.moveTrack(guitar.id, -5));
        assertEquals(0, project.indexOf(guitar.id));
        assertFalse(timeline.moveTrack(guitar.id, 0));

        Clip c = clip(guitar);
        timeline.selectClip(c.id, false);
        assertTrue(timeline.deleteTrack(guitar.id));
        assertEquals(2, project.tracks.size());
        assertTrue(project.clip(c.id).isEmpty(), "the clips go with the track");
        assertFalse(timeline.selection().hasClips());
        assertNull(timeline.selection().trackId());
        assertFalse(timeline.deleteTrack(guitar.id));
        assertInvariants(project);
    }

    @Test
    void refusesMoreTracksThanTheEngineCanPlay() {
        while (project.tracks.size() < 8) timeline.addTrack(null);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> timeline.addTrack("one too many"));
        assertTrue(e.getMessage().contains("8"));
        assertEquals(8, project.tracks.size());
    }

    @Test
    void mixerValuesAreClampedAndArmingIsExclusive() {
        assertTrue(timeline.setTrackGainDb(guitar.id, -6.0));
        assertEquals(-6.0, guitar.gainDb);
        timeline.setTrackGainDb(guitar.id, 50);
        assertEquals(Timeline.MAX_TRACK_GAIN_DB, guitar.gainDb);
        timeline.setTrackGainDb(guitar.id, -200);
        assertEquals(Timeline.MIN_TRACK_GAIN_DB, guitar.gainDb);
        assertFalse(timeline.setTrackGainDb(guitar.id, Double.NaN));
        timeline.setTrackPan(guitar.id, 3);
        assertEquals(1.0, guitar.pan);
        timeline.setTrackPan(guitar.id, -0.3);
        assertEquals(-0.3, guitar.pan);
        assertTrue(timeline.setTrackMute(guitar.id, true));
        assertFalse(timeline.setTrackMute(guitar.id, true));
        assertTrue(timeline.setTrackSolo(bass.id, true));
        assertTrue(guitar.mute && bass.solo);

        assertTrue(timeline.setArmed(guitar.id, true));
        assertTrue(timeline.setArmed(bass.id, true));
        assertFalse(guitar.armed, "one input is recorded at a time: arming a track disarms the others");
        assertTrue(bass.armed);
        assertSame(bass, project.armedTrack().orElseThrow());
        assertTrue(timeline.setArmed(bass.id, false));
        assertTrue(project.armedTrack().isEmpty());
        assertTrue(timeline.setStereoInput(bass.id, true));
        assertTrue(bass.stereoInput);

        RigModel rig = RigModel.defaultRig(EngineDescription.bundled());
        assertTrue(timeline.setTrackRig(guitar.id, rig));
        assertNotNull(guitar.rig);
        assertTrue(guitar.rig != rig, "the track keeps its own copy");
        assertTrue(timeline.setTrackRigEnabled(guitar.id, false));
        assertFalse(guitar.hasActiveRig());
        assertTrue(timeline.setTrackRig(guitar.id, null));
        assertNull(guitar.rig);
        assertFalse(timeline.setTrackRig(guitar.id, null));
        assertInvariants(project);
    }

    // ------------------------------------------------------------------ clips
    @Test
    void addClipValidatesAndBringsValuesIntoRange() {
        Clip whole = timeline.addClip(guitar.id, "audio/a.wav", "a", -3.0, 6.0);
        assertEquals(0.0, whole.start, "a clip cannot start before zero");
        assertEquals(6.0, whole.length);
        assertEquals(0.0, whole.offset);

        Clip tooLong = new Clip();
        tooLong.file = "audio/a.wav";
        tooLong.offset = 2.0;
        tooLong.length = 100.0;
        tooLong.fileDuration = 6.0;
        tooLong.fadeIn = 50;
        tooLong.fadeOut = 50;
        tooLong.gainDb = 99;
        assertSame(tooLong, timeline.addClip(guitar.id, tooLong));
        assertEquals(4.0, tooLong.length, "never beyond the end of the file");
        assertEquals(Timeline.MAX_CLIP_GAIN_DB, tooLong.gainDb);
        assertEquals(4.0, tooLong.fadeIn + tooLong.fadeOut, 1e-9);

        assertNull(timeline.addClip("no such track", "audio/a.wav", "a", 0, 6.0));
        assertNull(timeline.addClip(guitar.id, "", "a", 0, 6.0));
        assertNull(timeline.addClip(guitar.id, "audio/a.wav", "a", 0, 0.0), "a clip needs a length");
        Clip beyond = new Clip();
        beyond.file = "audio/a.wav";
        beyond.offset = 7.0;
        beyond.length = 1.0;
        beyond.fileDuration = 6.0;
        assertNull(timeline.addClip(guitar.id, beyond), "an offset after the end of the file leaves nothing to play");
        Clip nan = new Clip();
        nan.file = "audio/a.wav";
        nan.length = Double.NaN;
        assertNull(timeline.addClip(guitar.id, nan));
        assertEquals(2, guitar.clips.size());
        assertEquals(6.0, timeline.length());
        assertInvariants(project);
    }

    @Test
    void movesClipsInTimeAndAcrossTracks() {
        Clip c = clip(guitar);
        String id = c.id;
        assertTrue(timeline.moveClip(c.id, 7.5, null));
        assertEquals(7.5, c.start);
        assertEquals(1.0, c.offset, "moving does not change which part of the file is heard");
        assertEquals(4.0, c.length);
        assertTrue(timeline.moveClip(c.id, -4.0, null));
        assertEquals(0.0, c.start);
        assertFalse(timeline.moveClip(c.id, 0.0, null), "no change, no edit");
        assertFalse(timeline.moveClip(c.id, 0.0, guitar.id));

        assertTrue(timeline.moveClip(c.id, 3.0, bass.id));
        assertTrue(guitar.clips.isEmpty());
        assertSame(c, bass.clips.get(0));
        assertEquals(id, c.id);
        assertEquals(3.0, c.start);
        assertTrue(timeline.moveClip(c.id, 3.0, guitar.id), "changing only the track is a move too");
        assertFalse(timeline.moveClip("nope", 1.0, null));
        assertFalse(timeline.moveClip(c.id, Double.NaN, null));

        // several clips keep their distance, and none is pushed before zero
        Clip d = clip(guitar);
        timeline.moveClip(d.id, 5.0, null);
        assertTrue(timeline.moveClips(List.of(c.id, d.id), -10.0, null));
        assertEquals(0.0, c.start);
        assertEquals(2.0, d.start);
        assertInvariants(project);
    }

    @Test
    void trimsTheStartWithoutMovingTheAudio() {
        Clip c = clip(guitar);  // start 2, offset 1, length 4 on a 10 s file
        assertTrue(timeline.trimStart(c.id, 3.5));
        assertEquals(3.5, c.start);
        assertEquals(2.5, c.offset);
        assertEquals(2.5, c.length);
        assertEquals(6.0, c.end(), 1e-12, "the right edge stays where it was");

        // extending to the left stops at the beginning of the file
        assertTrue(timeline.trimStart(c.id, -5.0));
        assertEquals(0.0, c.offset);
        assertEquals(1.0, c.start);
        assertEquals(5.0, c.length);
        assertFalse(timeline.trimStart(c.id, 0.2), "already at the start of the file");

        // ...and at time zero when the file would allow more
        Clip early = new Clip();
        early.file = "audio/riff.wav";
        early.start = 0.5;
        early.offset = 3.0;
        early.length = 2.0;
        early.fileDuration = 10.0;
        timeline.addClip(guitar.id, early);
        timeline.trimStart(early.id, -2.0);
        assertEquals(0.0, early.start);
        assertEquals(2.5, early.offset);
        assertEquals(2.5, early.length);

        // the left edge cannot cross the right edge
        timeline.trimStart(c.id, 99.0);
        assertEquals(Timeline.MIN_CLIP_LENGTH, c.length, 1e-9);
        assertEquals(6.0, c.end(), 1e-9);
        assertInvariants(project);
    }

    @Test
    void trimsTheEndNeverBeyondTheFile() {
        Clip c = clip(guitar);  // offset 1 of a 10 s file: at most 9 s long
        assertTrue(timeline.trimEnd(c.id, 4.0));
        assertEquals(2.0, c.length);
        assertEquals(2.0, c.start);
        assertEquals(1.0, c.offset);
        assertTrue(timeline.trimEnd(c.id, 100.0));
        assertEquals(9.0, c.length, "the clip ends where the file ends");
        assertFalse(timeline.trimEnd(c.id, 200.0));
        assertTrue(timeline.trimEnd(c.id, -3.0));
        assertEquals(Timeline.MIN_CLIP_LENGTH, c.length);

        Clip unknownLength = new Clip();
        unknownLength.file = "audio/stream.mp3";
        unknownLength.length = 3.0;
        timeline.addClip(guitar.id, unknownLength);
        timeline.trimEnd(unknownLength.id, 50.0);
        assertEquals(50.0, unknownLength.length, "without a known file length there is no limit");

        // trimming shortens fades that no longer fit
        timeline.trimEnd(c.id, 6.0);
        timeline.setClipFades(c.id, 1.5, 2.0);
        timeline.trimEnd(c.id, 4.0);
        assertEquals(2.0, c.length);
        assertEquals(1.5, c.fadeIn);
        assertEquals(0.5, c.fadeOut);
        assertInvariants(project);
    }

    @Test
    void splitsAClipIntoTwoOnTheSameFile() {
        Clip c = clip(guitar);
        timeline.setClipFades(c.id, 0.5, 0.75);
        timeline.setClipGainDb(c.id, -3.0);
        Clip right = timeline.split(c.id, 3.5);
        assertNotNull(right);
        assertNotEquals(c.id, right.id);
        assertEquals(2, guitar.clips.size());
        // left part
        assertEquals(2.0, c.start);
        assertEquals(1.0, c.offset);
        assertEquals(1.5, c.length);
        assertEquals(0.5, c.fadeIn);
        assertEquals(0.0, c.fadeOut, "the cut has no fade");
        // right part continues in the file exactly where the left one stops
        assertEquals(3.5, right.start);
        assertEquals(2.5, right.offset);
        assertEquals(2.5, right.length);
        assertEquals(0.0, right.fadeIn);
        assertEquals(0.75, right.fadeOut);
        assertEquals(c.file, right.file);
        assertEquals(-3.0, right.gainDb);
        assertEquals(c.offset + c.length, right.offset, 1e-12);
        assertEquals(6.0, right.end(), 1e-12);

        assertNull(timeline.split(c.id, 2.0), "a cut at the edge makes nothing");
        assertNull(timeline.split(c.id, 3.5));
        assertNull(timeline.split(c.id, 50.0));
        assertNull(timeline.split("nope", 3.0));
        assertEquals(2, guitar.clips.size());

        // several clips at once are one undo step
        Clip other = clip(bass);
        int depth = timeline.undoDepth();
        List<Clip> made = timeline.splitClips(List.of(right.id, other.id, c.id), 4.5);
        assertEquals(2, made.size(), "only the clips that span the position are cut");
        assertEquals(depth + 1, timeline.undoDepth());
        timeline.undo();
        assertEquals(2, guitar.clips.size());
        assertEquals(1, bass.clips.size());
        assertInvariants(project);
    }

    @Test
    void duplicatesAndDeletesClips() {
        Clip c = clip(guitar);
        Clip copy = timeline.duplicateClip(c.id);
        assertNotEquals(c.id, copy.id);
        assertEquals(c.end(), copy.start, "the copy follows the original");
        assertEquals(c.offset, copy.offset);
        assertEquals(c.length, copy.length);
        assertEquals(c.file, copy.file);
        assertNull(timeline.duplicateClip("nope"));

        timeline.selectClip(c.id, false);
        timeline.selectClip(copy.id, true);
        assertTrue(timeline.deleteClip(c.id));
        assertEquals(List.of(copy.id), timeline.selection().clips(), "a deleted clip leaves the selection");
        assertFalse(timeline.deleteClip(c.id));
        Clip third = clip(bass);
        assertEquals(2, timeline.deleteClips(List.of(copy.id, third.id, "nope")));
        assertEquals(0, project.clipCount());
        timeline.undo();
        assertEquals(2, project.clipCount(), "deleting several clips is one undo step");
        assertInvariants(project);
    }

    @Test
    void clipGainFadesAndNameAreLimited() {
        Clip c = clip(guitar);
        assertTrue(timeline.setClipGainDb(c.id, 6.0));
        timeline.setClipGainDb(c.id, 100);
        assertEquals(Timeline.MAX_CLIP_GAIN_DB, c.gainDb);
        timeline.setClipGainDb(c.id, -100);
        assertEquals(Timeline.MIN_CLIP_GAIN_DB, c.gainDb);
        assertTrue(timeline.setClipFades(c.id, 1.0, 0.5));
        assertFalse(timeline.setClipFades(c.id, 1.0, 0.5));
        timeline.setClipFades(c.id, 3.0, 3.0);
        assertEquals(3.0, c.fadeIn);
        assertEquals(1.0, c.fadeOut, "both fades together fit inside the clip");
        timeline.setClipFades(c.id, -1.0, 99.0);
        assertEquals(0.0, c.fadeIn);
        assertEquals(4.0, c.fadeOut);
        assertTrue(timeline.renameClip(c.id, " chorus "));
        assertEquals("chorus", c.name);
        assertFalse(timeline.renameClip(c.id, "chorus"));
        assertInvariants(project);
    }

    // ------------------------------------------------------------------ loop, tempo, grid
    @Test
    void loopRegionTempoAndTimeSignature() {
        assertFalse(timeline.setLoopEnabled(true), "an empty region cannot loop");
        assertTrue(timeline.setLoop(8.0, 4.0));
        assertEquals(4.0, project.loop.start, "the two ends may be given in either order");
        assertEquals(8.0, project.loop.end);
        assertFalse(project.loop.enabled);
        assertTrue(timeline.setLoopEnabled(true));
        assertTrue(project.loop.active());
        assertTrue(timeline.setLoop(-3.0, 2.0));
        assertEquals(0.0, project.loop.start);
        timeline.setLoop(5.0, 5.0);
        assertFalse(project.loop.enabled, "collapsing the region switches looping off");
        assertFalse(timeline.setLoop(5.0, 5.0));

        assertTrue(timeline.setTempo(97.5));
        assertEquals(97.5, project.tempo);
        timeline.setTempo(5);
        assertEquals(Timeline.MIN_TEMPO, project.tempo);
        timeline.setTempo(1000);
        assertEquals(Timeline.MAX_TEMPO, project.tempo);
        assertFalse(timeline.setTempo(Double.NaN));
        assertTrue(timeline.setBeatsPerBar(7));
        timeline.setBeatsPerBar(0);
        assertEquals(1, project.beatsPerBar);
        timeline.setBeatsPerBar(40);
        assertEquals(12, project.beatsPerBar);
        assertInvariants(project);
    }

    @Test
    void snapsToBarsBeatsOrSecondsAndCanBeSwitchedOff() {
        TimeGrid grid = new TimeGrid(120.0, 4);
        assertEquals(0.5, grid.secondsPerBeat());
        assertEquals(2.0, grid.secondsPerBar());
        assertEquals(4.0, grid.barStart(3));
        assertEquals(2.0, grid.snap(2.9, SnapMode.BAR));
        assertEquals(4.0, grid.snap(3.1, SnapMode.BAR));
        assertEquals(3.0, grid.snap(2.9, SnapMode.BEAT));
        assertEquals(2.75, grid.snap(2.7, SnapMode.HALF_BEAT));
        assertEquals(2.625, grid.snap(2.6, SnapMode.QUARTER_BEAT));
        assertEquals(3.0, grid.snap(2.6, SnapMode.SECOND));
        assertEquals(2.6, grid.snap(2.613, SnapMode.TENTH), 1e-9);
        assertEquals(2.613, grid.snap(2.613, SnapMode.OFF));
        assertEquals(0.0, grid.snap(-4.0, SnapMode.OFF), "never negative");
        assertEquals(0.0, grid.snap(-0.9, SnapMode.BAR));
        assertEquals(0.0, grid.step(SnapMode.OFF));

        assertEquals(new TimeGrid.BarBeat(1, 1, 0.0), round(grid.position(0.0)));
        assertEquals(new TimeGrid.BarBeat(2, 3, 0.5), round(grid.position(3.25)));
        assertEquals("1.1.00", grid.format(0.0));
        assertEquals("2.3.50", grid.format(3.25));
        assertEquals("5.1.00", grid.format(8.0));
        TimeGrid waltz = new TimeGrid(90.0, 3);
        assertEquals(2.0, waltz.secondsPerBar(), 1e-12);
        assertEquals("3.2.00", waltz.format(4.0 + 2.0 / 3.0));
        assertEquals(120.0, new TimeGrid(0, 0).tempo(), "nonsense falls back to 120 in 4/4");

        // the timeline snaps with its project's tempo and the chosen mode
        assertEquals(SnapMode.BEAT, timeline.snapMode());
        assertEquals(1.5, timeline.snap(1.6));
        timeline.setTempo(60);
        assertEquals(2.0, timeline.snap(1.6));
        timeline.setSnapMode(SnapMode.OFF);
        assertEquals(1.6, timeline.snap(1.6));
        timeline.setSnapMode(null);
        assertEquals(SnapMode.OFF, timeline.snapMode());
    }

    private static TimeGrid.BarBeat round(TimeGrid.BarBeat p) { return new TimeGrid.BarBeat(p.bar(), p.beat(), Math.round(p.fraction() * 1000.0) / 1000.0); }

    // ------------------------------------------------------------------ selection
    @Test
    void selectsClipsTracksAndTimeRanges() {
        Clip a = clip(guitar), b = clip(bass);
        events.clear();
        timeline.selectClip(a.id, false);
        assertEquals(List.of(a.id), timeline.selection().clips());
        assertEquals(guitar.id, timeline.selection().trackId(), "selecting a clip selects its track");
        timeline.selectClip(b.id, true);
        assertEquals(List.of(a.id, b.id), timeline.selection().clips());
        assertEquals(b.id, timeline.selection().primaryClip());
        timeline.selectClip(a.id, true);
        assertEquals(List.of(b.id), timeline.selection().clips(), "selecting again with the modifier removes the clip");
        timeline.selectClip(a.id, false);
        assertEquals(List.of(a.id), timeline.selection().clips());
        timeline.selectClip("nope", false);
        assertEquals(List.of(a.id), timeline.selection().clips());
        timeline.selectAllClips();
        assertEquals(2, timeline.selection().clips().size());
        timeline.clearClipSelection();
        assertFalse(timeline.selection().hasClips());
        assertNull(timeline.selection().primaryClip());

        timeline.selectTrack(bass.id);
        assertSame(bass, timeline.selectedTrack().orElseThrow());
        timeline.selectTrack("nope");
        assertTrue(timeline.selectedTrack().isEmpty());

        timeline.setTimeRange(6.0, 2.5);
        assertTrue(timeline.selection().hasRange());
        assertEquals(2.5, timeline.selection().rangeStart());
        assertEquals(6.0, timeline.selection().rangeEnd());
        assertEquals(3.5, timeline.selection().rangeLength());
        timeline.setTimeRange(4.0, 4.0);
        assertFalse(timeline.selection().hasRange(), "an empty range is no range");
        timeline.setTimeRange(1.0, 2.0);
        timeline.clearTimeRange();
        assertFalse(timeline.selection().hasRange());

        assertTrue(events.stream().allMatch(e -> e.change() == Timeline.Change.SELECTION));
        assertFalse(timeline.canUndo() && timeline.undoLabel().contains("elect"), "selecting is not an edit");
        int depth = timeline.undoDepth();
        timeline.selectClip(b.id, false);
        assertEquals(depth, timeline.undoDepth());
    }

    // ------------------------------------------------------------------ undo / redo
    @Test
    void everyEditCanBeUndoneAndRedone() {
        Clip c = clip(guitar);
        c.diFile = "audio/riff DI.wav";
        List<Runnable> edits = List.of(
                () -> timeline.addTrack("Keys"),
                () -> timeline.renameTrack(guitar.id, "Renamed"),
                () -> timeline.setTrackColor(guitar.id, "#b58cff"),
                () -> timeline.moveTrack(guitar.id, 1),
                () -> timeline.setTrackGainDb(guitar.id, -9.0),
                () -> timeline.setTrackPan(guitar.id, 0.5),
                () -> timeline.setTrackMute(guitar.id, true),
                () -> timeline.setTrackSolo(guitar.id, true),
                () -> timeline.setArmed(guitar.id, true),
                () -> timeline.setStereoInput(guitar.id, true),
                () -> timeline.setTrackRig(guitar.id, RigModel.defaultRig(EngineDescription.bundled())),
                () -> timeline.setTrackRigEnabled(guitar.id, false),
                () -> timeline.addClip(bass.id, "audio/b.wav", "b", 1.0, 3.0),
                () -> timeline.moveClip(c.id, 5.0, bass.id),
                () -> timeline.trimStart(c.id, 6.0),
                () -> timeline.trimEnd(c.id, 7.0),
                () -> timeline.split(c.id, 6.5),
                () -> timeline.duplicateClip(c.id),
                () -> timeline.setClipGainDb(c.id, 4.0),
                () -> timeline.setClipFades(c.id, 0.1, 0.2),
                () -> timeline.renameClip(c.id, "renamed clip"),
                () -> timeline.addTake(c.id, "audio/reamp.wav", 12.0, "reamp", Clip.SOURCE_REAMP, "Crunch"),
                () -> timeline.setActiveTake(c.id),
                () -> timeline.placeDiOnNewTrack(c.id, RigModel.defaultRig(EngineDescription.bundled())),
                () -> timeline.setLoop(1.0, 5.0),
                () -> timeline.setLoopEnabled(true),
                () -> timeline.setTempo(140.0),
                () -> timeline.setBeatsPerBar(3),
                () -> timeline.deleteClip(c.id),
                () -> timeline.deleteTrack(bass.id));
        List<String> states = new ArrayList<>();
        states.add(ProjectFormat.write(project));
        for (Runnable edit : edits) {
            int depth = timeline.undoDepth();
            edit.run();
            timeline.endGesture();
            assertEquals(depth + 1, timeline.undoDepth(), "edit " + states.size() + " must be exactly one undo step");
            String state = ProjectFormat.write(project);
            assertNotEquals(states.get(states.size() - 1), state, "edit " + states.size() + " changed nothing");
            states.add(state);
            assertInvariants(project);
        }
        // all the way back...
        for (int i = states.size() - 2; i >= 0; i--) {
            assertTrue(timeline.canUndo());
            assertTrue(timeline.undo());
            assertEquals(states.get(i), ProjectFormat.write(project), "undo to state " + i);
        }
        // ...and forward again
        for (int i = 1; i < states.size(); i++) {
            assertTrue(timeline.canRedo());
            assertTrue(timeline.redo());
            assertEquals(states.get(i), ProjectFormat.write(project), "redo to state " + i);
        }
        assertFalse(timeline.canRedo());
        assertFalse(timeline.redo());
    }

    @Test
    void undoHistoryIsBoundedLabelledAndDropsRedoOnANewEdit() {
        Timeline fresh = new Timeline(new Project());
        assertFalse(fresh.canUndo());
        assertFalse(fresh.undo());
        Track t = fresh.addTrack("T");
        assertEquals("Add track", fresh.undoLabel());
        for (int i = 0; i < Timeline.HISTORY_LIMIT + 25; i++) fresh.renameTrack(t.id, "name " + i);
        assertEquals(Timeline.HISTORY_LIMIT, fresh.undoDepth(), "the history is bounded");
        assertEquals("Rename track", fresh.undoLabel());
        while (fresh.canUndo()) fresh.undo();
        assertEquals("name 24", fresh.project().tracks.get(0).name, "the oldest steps were dropped, the rest undone");
        assertEquals("Rename track", fresh.redoLabel());
        fresh.redo();
        fresh.redo();
        assertEquals("name 26", fresh.project().tracks.get(0).name);
        fresh.renameTrack(t.id, "a different future");
        assertFalse(fresh.canRedo(), "a new edit discards what could have been redone");
        fresh.undo();
        assertEquals("name 26", fresh.project().tracks.get(0).name);

        UndoHistory<String> h = new UndoHistory<>(2);
        h.push("a", "s0");
        h.push("b", "s1");
        h.push("c", "s2");
        assertEquals(2, h.undoDepth());
        assertEquals("s2", h.undo("s3"));
        assertEquals("s1", h.undo("s2"));
        assertNull(h.undo("s1"));
        assertEquals("s2", h.redo("s1"));
        assertEquals(1, h.redoDepth());
        h.clear();
        assertFalse(h.canUndo() || h.canRedo());
    }

    @Test
    void continuousGesturesCollapseIntoOneUndoStep() {
        Clip c = clip(guitar);
        int depth = timeline.undoDepth();
        for (int i = 1; i <= 40; i++) timeline.moveClip(c.id, 2.0 + i * 0.05, null);  // a drag
        assertEquals(depth + 1, timeline.undoDepth());
        timeline.endGesture();
        for (int i = 1; i <= 10; i++) timeline.moveClip(c.id, 4.0 + i * 0.05, null);  // a second drag of the same clip
        assertEquals(depth + 2, timeline.undoDepth());
        timeline.undo();
        assertEquals(4.0, c.start, 1e-9, "undo returns to where the second drag began");
        timeline.undo();
        assertEquals(2.0, c.start, 1e-9);

        // a fader ride, interrupted by another edit, is two steps
        depth = timeline.undoDepth();
        for (int i = 0; i < 20; i++) timeline.setTrackGainDb(guitar.id, -i);
        timeline.setTrackPan(guitar.id, 0.3);
        for (int i = 0; i < 20; i++) timeline.setTrackGainDb(guitar.id, -20 - i);
        assertEquals(depth + 3, timeline.undoDepth());

        // trimming, loop dragging and tempo spinning coalesce as well
        depth = timeline.undoDepth();
        for (int i = 0; i < 5; i++) timeline.trimEnd(c.id, 5.0 - i * 0.1);
        for (int i = 0; i < 5; i++) timeline.setLoop(1.0, 2.0 + i);
        for (int i = 0; i < 5; i++) timeline.setTempo(100 + i);
        assertEquals(depth + 3, timeline.undoDepth());

        // compound: several different edits, one step
        depth = timeline.undoDepth();
        timeline.compound("Import files", () -> {
            Track t = timeline.addTrack("Imported");
            timeline.addClip(t.id, "audio/i.wav", "i", 0, 2.0);
            timeline.addClip(t.id, "audio/j.wav", "j", 2.0, 2.0);
        });
        assertEquals(depth + 1, timeline.undoDepth());
        assertEquals("Import files", timeline.undoLabel());
        timeline.undo();
        assertEquals(2, project.tracks.size());
    }

    @Test
    void undoRestoresTheSameObjectsIdsAndReportsWhatChanged() {
        Clip c = clip(guitar);
        String clipId = c.id, trackId = guitar.id;
        timeline.selectClip(c.id, false);
        project.markSaved(project.changeCount());
        assertFalse(project.dirty());
        events.clear();
        timeline.deleteClip(c.id);
        assertTrue(project.dirty(), "an edit makes the project dirty");
        assertEquals(Timeline.Change.STRUCTURE, events.get(events.size() - 1).change());
        timeline.undo();
        assertEquals(Timeline.Change.RESTORED, events.get(events.size() - 1).change());
        assertSame(project, timeline.project());
        assertSame(guitar, project.tracks.get(0), "tracks keep their identity across undo");
        assertEquals(trackId, project.tracks.get(0).id);
        assertEquals(clipId, project.tracks.get(0).clips.get(0).id, "ids survive undo");
        timeline.redo();
        assertFalse(timeline.selection().hasClips(), "the selection never points at clips that are gone");

        events.clear();
        timeline.setTrackGainDb(trackId, -3);
        timeline.renameTrack(trackId, "x");
        timeline.setLoop(0, 4);
        timeline.setTempo(100);
        assertEquals(List.of(Timeline.Change.MIX, Timeline.Change.META, Timeline.Change.LOOP, Timeline.Change.TEMPO), events.stream().map(Timeline.Event::change).toList());
        assertEquals(trackId, events.get(0).trackId());

        // a change made behind the timeline's back invalidates the history
        project.tracks.add(new Track());
        timeline.notifyExternalChange();
        assertFalse(timeline.canUndo());
        assertEquals(Timeline.Change.RESTORED, events.get(events.size() - 1).change());
    }

    // ------------------------------------------------------------------ takes
    @Test
    void takesFormAGroupWithExactlyOneActive() {
        Clip original = clip(guitar);
        original.diFile = "audio/riff DI.wav";
        timeline.selectClip(original.id, false);
        assertEquals(List.of(original), timeline.takes(original.id));

        Clip reamp = timeline.addTake(original.id, "audio/riff reamp.wav", 12.5, "riff (re-amp)", Clip.SOURCE_REAMP, "High Gain");
        assertNotNull(reamp);
        assertNotNull(original.takeGroup);
        assertEquals(original.takeGroup, reamp.takeGroup);
        assertEquals(1, original.takeNumber);
        assertEquals(2, reamp.takeNumber);
        assertTrue(original.muted, "the new take becomes the active one");
        assertFalse(reamp.muted);
        assertEquals(original.start, reamp.start);
        assertEquals(original.offset, reamp.offset);
        assertEquals(original.length, reamp.length);
        assertEquals(12.5, reamp.fileDuration);
        assertEquals("audio/riff DI.wav", reamp.diFile, "the DI stays linked, so the take can be re-amped again");
        assertEquals("High Gain", reamp.tone);
        assertEquals(List.of(reamp.id), timeline.selection().clips(), "the selection follows the audible take");
        assertEquals(List.of(original, reamp), timeline.takes(reamp.id));

        Clip third = timeline.addTake(reamp.id, "audio/riff reamp 2.wav", 12.5, null, Clip.SOURCE_REAMP, "Clean");
        assertEquals(3, third.takeNumber);
        assertEquals("riff (re-amp)", third.name);
        assertEquals(List.of(true, true, false), timeline.takes(third.id).stream().map(x -> x.muted).toList());
        assertNull(timeline.addTake("nope", "audio/x.wav", 5, "x", null, null));
        assertNull(timeline.addTake(original.id, "audio/short.wav", 0.5, "x", null, null), "a file that ends before the clip's offset cannot be a take");

        // compare by switching
        assertTrue(timeline.setActiveTake(original.id));
        assertEquals(List.of(false, true, true), timeline.takes(original.id).stream().map(x -> x.muted).toList());
        assertEquals(List.of(original.id), timeline.selection().clips());
        assertFalse(timeline.setActiveTake(original.id), "already active");
        assertFalse(timeline.setActiveTake("nope"));
        assertEquals(1, guitar.activeClips().size());
        assertEquals(6.0, timeline.length(), "inactive takes do not count");
        assertInvariants(project);

        // moving and re-tracking keeps the alternatives together
        timeline.moveClip(original.id, 10.0, bass.id);
        assertEquals(3, bass.clips.size());
        assertTrue(bass.clips.stream().allMatch(x -> x.start == 10.0));
        assertInvariants(project);

        // a cut applies to every take; the right parts are a group of their own
        Clip right = timeline.split(original.id, 12.0);
        assertEquals(6, bass.clips.size());
        assertNotEquals(original.takeGroup, right.takeGroup);
        assertEquals(3, timeline.takes(right.id).size());
        assertEquals(3, timeline.takes(original.id).size());
        assertFalse(right.muted);
        assertTrue(timeline.takes(right.id).stream().allMatch(x -> x.start == 12.0 && x.length == 2.0));
        assertInvariants(project);
        // ...so different takes can be chosen for the two halves
        Clip rightTake3 = timeline.takes(right.id).get(2);
        assertTrue(timeline.setActiveTake(rightTake3.id));
        assertFalse(original.muted);
        assertInvariants(project);

        // deleting the active take brings back the newest remaining one; the last one standing is an ordinary clip
        assertTrue(timeline.deleteClip(rightTake3.id));
        assertEquals(2, timeline.takes(right.id).size());
        assertEquals(1, timeline.takes(right.id).stream().filter(x -> !x.muted).count());
        assertInvariants(project);
        timeline.deleteClip(timeline.takes(right.id).get(1).id);
        assertNull(right.takeGroup);
        assertFalse(right.muted);
        assertInvariants(project);
        assertEquals(3, timeline.deleteTakeGroup(original.id));
        assertEquals(List.of(right), bass.clips);
        assertInvariants(project);
    }

    @Test
    void placesTheDiOnANewTrackWithAnInsertRig() {
        Clip take = clip(guitar);
        take.diFile = "audio/riff DI.wav";
        take.takeNumber = 1;
        RigModel rig = RigModel.defaultRig(EngineDescription.bundled());
        int depth = timeline.undoDepth();
        Track di = timeline.placeDiOnNewTrack(take.id, rig);
        assertNotNull(di);
        assertEquals(depth + 1, timeline.undoDepth(), "one undo step");
        assertEquals(List.of("Guitar", "Guitar DI", "Bass"), project.tracks.stream().map(t -> t.name).toList());
        assertTrue(di.hasActiveRig());
        Clip dry = di.clips.get(0);
        assertEquals("audio/riff DI.wav", dry.file);
        assertEquals(Clip.SOURCE_DI, dry.source);
        assertFalse(dry.hasDi());
        assertEquals(take.start, dry.start);
        assertEquals(take.offset, dry.offset);
        assertEquals(take.length, dry.length);
        assertEquals(1, guitar.clips.size(), "the original take is untouched");
        assertInvariants(project);
        timeline.undo();
        assertEquals(2, project.tracks.size());

        Clip noDi = clip(bass);
        assertNull(timeline.placeDiOnNewTrack(noDi.id, rig), "no DI was recorded for this clip");
        assertNull(timeline.placeDiOnNewTrack("nope", rig));
    }

    @Test
    void recordedTakesAreAddedAsOneStep() {
        List<Clip> takes = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            Clip c = new Clip();
            c.file = "audio/Guitar take 01.wav";
            c.start = 8.0;
            c.offset = (i - 1) * 4.0;
            c.length = 4.0;
            c.fileDuration = 12.0;
            c.takeGroup = "g";
            c.takeNumber = i;
            c.muted = i != 3;
            takes.add(c);
        }
        Clip broken = new Clip();
        broken.file = "";
        takes.add(broken);
        int depth = timeline.undoDepth();
        List<Clip> added = timeline.addRecordedTakes(guitar.id, takes);
        assertEquals(3, added.size());
        assertEquals(depth + 1, timeline.undoDepth());
        assertEquals("Record take", timeline.undoLabel());
        assertEquals(1, guitar.activeClips().size());
        assertTrue(timeline.addRecordedTakes("nope", takes).isEmpty());
        assertInvariants(project);
        timeline.undo();
        assertTrue(guitar.clips.isEmpty());
    }

    // ------------------------------------------------------------------ everything together
    @Test
    void randomEditingNeverBreaksAnInvariant() {
        Random r = new Random(20261202);
        RigModel rig = RigModel.defaultRig(EngineDescription.bundled());
        for (int step = 0; step < 4000; step++) {
            List<Track> tracks = project.tracks;
            Track t = tracks.isEmpty() ? null : tracks.get(r.nextInt(tracks.size()));
            List<Clip> clips = new ArrayList<>();
            for (Track x : tracks) clips.addAll(x.clips);
            Clip c = clips.isEmpty() ? null : clips.get(r.nextInt(clips.size()));
            String tid = t == null ? "none" : t.id, cid = c == null ? "none" : c.id;
            double time = r.nextDouble() * 40.0 - 5.0;
            switch (r.nextInt(28)) {
                case 0 -> { if (tracks.size() < 8) timeline.addTrack("T" + step); }
                case 1 -> { if (tracks.size() > 2) timeline.deleteTrack(tid); }
                case 2 -> timeline.moveTrack(tid, r.nextInt(9) - 1);
                case 3, 4, 5 -> {
                    Clip n = new Clip();
                    n.file = "audio/f" + r.nextInt(5) + ".wav";
                    n.start = time;
                    n.fileDuration = r.nextBoolean() ? 0.0 : 1.0 + r.nextDouble() * 20.0;
                    n.offset = r.nextDouble() * 3.0 - 0.5;
                    n.length = r.nextDouble() * 15.0 - 1.0;
                    n.fadeIn = r.nextDouble() * 4 - 1;
                    n.fadeOut = r.nextDouble() * 4 - 1;
                    n.gainDb = r.nextDouble() * 200 - 100;
                    timeline.addClip(tid, n);
                }
                case 6, 7 -> timeline.moveClip(cid, time, r.nextBoolean() ? tid : null);
                case 8, 9 -> timeline.trimStart(cid, time);
                case 10, 11 -> timeline.trimEnd(cid, time);
                case 12, 13 -> timeline.split(cid, c == null ? time : c.start + r.nextDouble() * c.length);
                case 14 -> timeline.duplicateClip(cid);
                case 15 -> timeline.deleteClip(cid);
                case 16 -> timeline.setClipFades(cid, r.nextDouble() * 10 - 2, r.nextDouble() * 10 - 2);
                case 17 -> timeline.setClipGainDb(cid, r.nextDouble() * 200 - 100);
                case 18 -> timeline.addTake(cid, "audio/take" + step + ".wav", r.nextDouble() * 30.0, "take", Clip.SOURCE_REAMP, "tone");
                case 19 -> timeline.setActiveTake(cid);
                case 20 -> timeline.setLoop(time, r.nextDouble() * 40.0 - 5.0);
                case 21 -> timeline.setLoopEnabled(r.nextBoolean());
                case 22 -> timeline.setTempo(r.nextDouble() * 400.0);
                case 23 -> timeline.setArmed(tid, r.nextBoolean());
                case 24 -> { timeline.setTrackGainDb(tid, r.nextDouble() * 200 - 150); timeline.setTrackPan(tid, r.nextDouble() * 4 - 2); }
                case 25 -> timeline.undo();
                case 26 -> timeline.redo();
                default -> {
                    if (c != null) {
                        c.diFile = "audio/di.wav";
                        if (tracks.size() < 8) timeline.placeDiOnNewTrack(cid, rig);
                    }
                    timeline.moveClips(clips.stream().limit(3).map(x -> x.id).toList(), time - 10.0, null);
                    timeline.selectAllClips();
                    timeline.deleteTakeGroup(r.nextInt(6) == 0 ? cid : "none");
                }
            }
            if (r.nextInt(4) == 0) timeline.endGesture();
            assertInvariants(project);
            for (String id : timeline.selection().clips()) assertTrue(project.clip(id).isPresent(), "selected clip exists");
        }
        // and the result still round-trips through the file format untouched
        String json = ProjectFormat.write(project);
        assertEquals(json, ProjectFormat.write(ProjectFormat.parse(json)));
    }
}
