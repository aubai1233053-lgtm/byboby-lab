package com.bybobylab.projects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.testutil.TestAudio;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The project file format and the files of a project folder: round trip, upgrades, atomic saves, backups, autosave. */
class ProjectStoreTest {

    /** A project that uses every feature of the format. */
    static Project sample(Path folder) {
        EngineDescription d = EngineDescription.bundled();
        Project p = new Project();
        p.name = "Round Trip";
        p.tempo = 96.5;
        p.beatsPerBar = 3;
        p.loop.start = 2.0;
        p.loop.end = 6.5;
        p.loop.enabled = true;
        p.setFolder(folder);

        Track drums = new Track();
        drums.name = "Drums";
        drums.color = "#35d68a";
        drums.gainDb = -3.5;
        drums.pan = -0.4;
        drums.mute = true;
        Clip beat = new Clip();
        beat.name = "beat";
        beat.file = "audio/beat.wav";
        beat.start = 1.25;
        beat.offset = 0.5;
        beat.length = 3.0;
        beat.fileDuration = 8.0;
        beat.gainDb = 2.0;
        beat.fadeIn = 0.1;
        beat.fadeOut = 0.4;
        drums.clips.add(beat);

        Track guitar = new Track();
        guitar.name = "Guitar";
        guitar.solo = true;
        guitar.armed = true;
        guitar.stereoInput = true;
        guitar.rig = RigModel.defaultRig(d);
        guitar.rig.pedals.add(RigModel.newPedal(d, "overdrive"));
        guitar.rig.pedals.add(RigModel.newPedal(d, "delay"));
        guitar.rig.amp.model = "classicrock";
        guitar.rig.amp.params.put("gain", 7.5f);
        guitar.rig.normalise(d);
        guitar.rigEnabled = false;
        for (int take = 1; take <= 3; take++) {
            Clip c = new Clip();
            c.name = "Guitar take " + take;
            c.file = "audio/Guitar take 01.wav";
            c.diFile = "audio/Guitar take 01 DI.wav";
            c.start = 4.0;
            c.offset = (take - 1) * 4.0 + 0.012;
            c.length = 4.0;
            c.fileDuration = 12.5;
            c.takeGroup = "group-1";
            c.takeNumber = take;
            c.muted = take != 2;
            c.source = Clip.SOURCE_RECORDING;
            c.tone = "Crunch";
            guitar.clips.add(c);
        }
        p.tracks.add(drums);
        p.tracks.add(guitar);
        return p;
    }

    @Test
    void roundTripKeepsEverything(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("Round Trip");
        Project p = sample(folder);
        ProjectStore.save(folder, ProjectFormat.write(p), 20);
        for (String sub : List.of("audio", "exports", "presets", "backups")) assertTrue(Files.isDirectory(folder.resolve(sub)), sub);

        Project q = ProjectStore.load(folder);
        assertEquals(folder.toAbsolutePath().normalize(), q.folder());
        assertEquals(ProjectFormat.CURRENT_VERSION, q.formatVersion);
        assertEquals(p.id, q.id);
        assertEquals("Round Trip", q.name);
        assertEquals(96.5, q.tempo);
        assertEquals(3, q.beatsPerBar);
        assertTrue(q.loop.enabled);
        assertEquals(2.0, q.loop.start);
        assertEquals(6.5, q.loop.end);
        assertEquals(2, q.tracks.size());

        Track drums = q.tracks.get(0);
        assertEquals("#35d68a", drums.color);
        assertEquals(-3.5, drums.gainDb);
        assertEquals(-0.4, drums.pan);
        assertTrue(drums.mute);
        assertNull(drums.rig);
        Clip beat = drums.clips.get(0);
        assertEquals(p.tracks.get(0).clips.get(0).id, beat.id);
        assertEquals("audio/beat.wav", beat.file);
        assertEquals(1.25, beat.start);
        assertEquals(0.5, beat.offset);
        assertEquals(3.0, beat.length);
        assertEquals(8.0, beat.fileDuration);
        assertEquals(2.0, beat.gainDb);
        assertEquals(0.1, beat.fadeIn);
        assertEquals(0.4, beat.fadeOut);
        assertFalse(beat.hasDi());

        Track guitar = q.tracks.get(1);
        assertTrue(guitar.solo && guitar.armed && guitar.stereoInput);
        assertFalse(guitar.rigEnabled);
        assertNotNull(guitar.rig);
        assertEquals(p.tracks.get(1).rig.toJson(), guitar.rig.toJson());
        assertEquals("classicrock", guitar.rig.amp.model);
        assertEquals(2, guitar.rig.pedals.size());
        assertEquals(7.5f, guitar.rig.amp.params.get("gain"));
        List<Clip> takes = guitar.takeGroup("group-1");
        assertEquals(3, takes.size());
        assertEquals(List.of(true, false, true), takes.stream().map(c -> c.muted).toList());
        assertEquals("audio/Guitar take 01 DI.wav", takes.get(1).diFile);
        assertEquals(Clip.SOURCE_RECORDING, takes.get(1).source);
        assertEquals("Crunch", takes.get(1).tone);
        assertEquals(4.012, takes.get(1).offset, 1e-12);

        // the whole model survives unchanged
        assertEquals(ProjectFormat.write(p), ProjectFormat.write(q));
        // and nothing but text was stored: no audio in the project file
        assertTrue(Files.size(folder.resolve("project.json")) < 20_000);
    }

    @Test
    void relativePathsSurviveMovingTheProjectFolder(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("Song");
        Project p = new Project();
        p.setFolder(folder);
        Path inside = TestAudio.writeTone(folder.resolve("audio").resolve("riff.wav"));
        Path outside = TestAudio.writeTone(dir.resolve("elsewhere").resolve("loop.wav"));
        Track t = new Track();
        for (Path file : List.of(inside, outside)) {
            Clip c = new Clip();
            c.file = p.relativize(file);
            c.length = c.fileDuration = 1.0;
            t.clips.add(c);
        }
        p.tracks.add(t);
        assertEquals("audio/riff.wav", t.clips.get(0).file);
        assertTrue(Path.of(t.clips.get(1).file).isAbsolute(), "a file outside the project is referred to absolutely");
        ProjectStore.save(folder, ProjectFormat.write(p), 20);

        Path moved = dir.resolve("archive").resolve("Song (old)");
        Files.createDirectories(moved.getParent());
        Files.move(folder, moved);
        Project q = ProjectStore.load(moved);
        Path riff = q.resolve(q.tracks.get(0).clips.get(0).file);
        assertEquals(moved.resolve("audio").resolve("riff.wav").toAbsolutePath().normalize(), riff);
        assertTrue(Files.isRegularFile(riff));
        assertEquals(outside.toAbsolutePath().normalize(), q.resolve(q.tracks.get(0).clips.get(1).file));
        assertNull(q.resolve(""));
        assertNull(q.resolve(null));
    }

    @Test
    void upgradesFormatVersion1() {
        String v1 = """
                {"formatVersion":1,"name":"Old Song","bpm":96,"beatsPerBar":3,
                 "loopOn":true,"loopStart":2.0,"loopEnd":6.0,
                 "tracks":[{"id":"t1","name":"Guitar","volume":0.5,"pan":-0.25,"mute":false,"solo":true,"armed":true},
                           {"id":"t2","name":"Silent","volume":0.0}],
                 "clips":[{"id":"c1","track":"t1","name":"riff","file":"audio/riff.wav","start":1.0,"offset":0.25,"length":2.0,"volume":2.0,"take":2},
                          {"id":"c2","track":"t2","file":"audio/pad.wav","start":0,"length":4.0},
                          {"id":"c3","track":"gone","file":"audio/lost.wav","start":3,"length":1.0}]}
                """;
        Project p = ProjectFormat.parse(v1);
        assertEquals(ProjectFormat.CURRENT_VERSION, p.formatVersion);
        assertEquals("Old Song", p.name);
        assertEquals(96.0, p.tempo);
        assertEquals(3, p.beatsPerBar);
        assertTrue(p.loop.enabled);
        assertEquals(2.0, p.loop.start);
        assertEquals(6.0, p.loop.end);
        assertEquals(3, p.tracks.size(), "two tracks plus one for the clip whose track no longer exists");

        Track guitar = p.track("t1").orElseThrow();
        assertEquals(-6.02, guitar.gainDb, 0.01, "linear volume 0.5 becomes -6 dB");
        assertEquals(-0.25, guitar.pan);
        assertTrue(guitar.solo && guitar.armed);
        assertTrue(guitar.rigEnabled);
        Clip riff = guitar.clip("c1").orElseThrow();
        assertEquals(6.02, riff.gainDb, 0.01);
        assertEquals(1.0, riff.start);
        assertEquals(0.25, riff.offset);
        assertEquals(2.0, riff.length);
        assertEquals(2, riff.takeNumber);
        assertNull(riff.takeGroup);
        assertFalse(riff.muted);
        assertEquals(Clip.SOURCE_RECORDING, riff.source);

        assertEquals(-80.0, p.track("t2").orElseThrow().gainDb);
        assertEquals(1, p.track("t2").orElseThrow().clips.size());
        Track recovered = p.tracks.get(2);
        assertEquals("Recovered clips", recovered.name);
        assertEquals("audio/lost.wav", recovered.clips.get(0).file);
        // saving writes the current format
        assertTrue(ProjectFormat.write(p).contains("\"formatVersion\" : " + ProjectFormat.CURRENT_VERSION));
        assertFalse(ProjectFormat.write(p).contains("bpm"));
    }

    @Test
    void upgradesFormatVersion2() {
        String v2 = """
                {"formatVersion":2,"name":"Two","tempo":140,"loopOn":false,"loopStart":1,"loopEnd":3,
                 "tracks":[{"id":"a","name":"A","gainDb":-2.5,
                            "clips":[{"id":"x","file":"audio/x.wav","start":0.5,"length":1.5,"gainDb":1.0,"take":1}]}]}
                """;
        Project p = ProjectFormat.parse(v2);
        assertEquals(140.0, p.tempo);
        assertFalse(p.loop.enabled);
        assertEquals(1.0, p.loop.start);
        assertEquals(3.0, p.loop.end);
        Track a = p.tracks.get(0);
        assertEquals(-2.5, a.gainDb);
        assertTrue(a.rigEnabled);
        assertEquals(1, a.clips.get(0).takeNumber);
        assertEquals(1.0, a.clips.get(0).gainDb);
    }

    @Test
    void toleratesUnknownFieldsAndRefusesNewerOrBrokenFiles() {
        Project p = ProjectFormat.parse("""
                {"formatVersion":3,"name":"Future proof","somethingNew":{"a":[1,2,3]},
                 "tracks":[{"id":"t","name":"T","surprise":true,"clips":[{"id":"c","file":"audio/a.wav","length":2,"colourTag":"red"}]}]}
                """);
        assertEquals("Future proof", p.name);
        assertEquals(1, p.clipCount());

        ProjectException newer = assertThrows(ProjectException.class, () -> ProjectFormat.parse("{\"formatVersion\":99,\"name\":\"x\"}"));
        assertTrue(newer.getMessage().contains("newer version"), newer.getMessage());
        assertThrows(ProjectException.class, () -> ProjectFormat.parse("this is not json"));
        assertThrows(ProjectException.class, () -> ProjectFormat.parse("[1,2,3]"));
        assertThrows(ProjectException.class, () -> ProjectFormat.parse(""));
        // a file without a version is read as the oldest format
        assertEquals(100.0, ProjectFormat.parse("{\"name\":\"ancient\",\"bpm\":100}").tempo);
    }

    @Test
    void loadingRepairsDamagedValues() {
        Project p = ProjectFormat.parse("""
                {"formatVersion":3,"name":"","tempo":9000,"beatsPerBar":0,"loop":{"enabled":true,"start":5,"end":1},
                 "tracks":[null,
                   {"id":"dup","name":"A","gainDb":99,"pan":-7,"armed":true,"color":"blue",
                    "clips":[{"id":"c1","file":"audio/a.wav","start":-3,"offset":1,"length":50,"fileDuration":4,"fadeIn":9,"fadeOut":9,"gainDb":500},
                             {"id":"c1","file":"","length":1},
                             {"id":"c2","file":"audio/b.wav","length":0},
                             {"id":"g1","file":"audio/t.wav","length":1,"takeGroup":"g","takeNumber":1,"muted":true},
                             {"id":"g2","file":"audio/t.wav","length":1,"takeGroup":"g","takeNumber":2,"muted":true}]},
                   {"id":"dup","name":"B","armed":true}]}
                """);
        assertEquals("Untitled", p.name);
        assertEquals(120.0, p.tempo);
        assertEquals(4, p.beatsPerBar);
        assertFalse(p.loop.enabled);
        assertEquals(2, p.tracks.size());
        Track a = p.tracks.get(0), b = p.tracks.get(1);
        assertFalse(a.id.equals(b.id), "duplicate ids are replaced");
        assertEquals(12.0, a.gainDb);
        assertEquals(-1.0, a.pan);
        assertTrue(a.color.matches("#[0-9a-f]{6}"));
        assertTrue(a.armed);
        assertFalse(b.armed, "only one track stays armed");
        assertEquals(3, a.clips.size(), "clips without a file or without length are dropped");
        Clip c = a.clips.get(0);
        assertEquals(0.0, c.start);
        assertEquals(3.0, c.length, "the clip cannot be longer than the rest of the file");
        assertEquals(18.0, c.gainDb);
        assertTrue(c.fadeIn + c.fadeOut <= c.length + 1e-9);
        List<Clip> group = a.takeGroup("g");
        assertEquals(List.of(true, false), group.stream().map(x -> x.muted).toList(), "a group with no active take gets its newest take back");
    }

    @Test
    void savesAtomicallyAndRotatesBackups(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("Backups");
        Project p = new Project();
        for (int i = 1; i <= 9; i++) {
            p.name = "version " + i;
            ProjectStore.save(folder, ProjectFormat.write(p), 5);
            assertEquals("version " + i, ProjectStore.load(folder).name);
        }
        List<Path> backups = ProjectStore.backups(folder);
        assertEquals(5, backups.size(), "only the newest five are kept");
        // newest first: the backup made by the ninth save holds the eighth version
        assertEquals("version 8", ProjectFormat.parse(Files.readString(backups.get(0), StandardCharsets.UTF_8)).name);
        assertEquals("version 4", ProjectFormat.parse(Files.readString(backups.get(4), StandardCharsets.UTF_8)).name);
        try (Stream<Path> files = Files.list(folder)) {
            assertTrue(files.noneMatch(f -> f.getFileName().toString().endsWith(".tmp")), "no temporary file is left behind");
        }
        // a stale temporary file from a crashed save does not disturb the next one
        Files.writeString(folder.resolve("project.json.tmp"), "{ half written");
        p.name = "after crash";
        ProjectStore.save(folder, ProjectFormat.write(p), 5);
        assertEquals("after crash", ProjectStore.load(folder).name);
        assertFalse(Files.exists(folder.resolve("project.json.tmp")));
        assertEquals(5, ProjectStore.backups(folder).size());
    }

    @Test
    void detectsAndRecoversAutosave(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("Auto");
        Project p = new Project();
        p.name = "saved";
        ProjectStore.save(folder, ProjectFormat.write(p), 20);
        assertFalse(ProjectStore.hasNewerAutosave(folder));

        p.name = "unsaved work";
        ProjectStore.writeAutosave(folder, ProjectFormat.write(p));
        FileTime saved = Files.getLastModifiedTime(folder.resolve("project.json"));
        Files.setLastModifiedTime(folder.resolve("project.autosave.json"), FileTime.fromMillis(saved.toMillis() + 5000));
        assertTrue(ProjectStore.hasNewerAutosave(folder));
        assertEquals("saved", ProjectStore.load(folder).name, "the saved project is untouched by autosave");
        assertEquals("unsaved work", ProjectStore.loadAutosave(folder).name);

        // an autosave older than the project file is not offered
        Files.setLastModifiedTime(folder.resolve("project.autosave.json"), FileTime.fromMillis(saved.toMillis() - 5000));
        assertFalse(ProjectStore.hasNewerAutosave(folder));

        // saving makes the autosave obsolete and removes it
        ProjectStore.save(folder, ProjectFormat.write(p), 20);
        assertFalse(Files.exists(folder.resolve("project.autosave.json")));
        assertFalse(ProjectStore.hasNewerAutosave(folder));

        // an autosave without a project file (the save never happened) is still recoverable
        Path orphan = dir.resolve("Orphan");
        ProjectStore.writeAutosave(orphan, ProjectFormat.write(p));
        assertTrue(ProjectStore.hasNewerAutosave(orphan));
        assertThrows(IOException.class, () -> ProjectStore.load(orphan));
        ProjectStore.discardAutosave(orphan);
        assertFalse(ProjectStore.hasNewerAutosave(orphan));
    }
}
