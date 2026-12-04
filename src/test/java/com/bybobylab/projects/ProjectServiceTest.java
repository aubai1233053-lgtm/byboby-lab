package com.bybobylab.projects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.app.AppContext;
import com.bybobylab.recording.RecordingModule;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.testutil.TestAudio;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Project management through the service the application uses: create, open, save, organise, index, audio import. */
class ProjectServiceTest {
    private AppContext ctx;
    private ProjectService projects;
    private Path root, temp;

    @BeforeEach
    void setUp(@TempDir Path dir) {
        temp = dir;
        root = dir.resolve("projects");
        ctx = AppContext.forTests(dir.resolve("home"), List.of(new RecordingModule()));
        ctx.settings().put(SettingKeys.PROJECTS_FOLDER, root.toString());
        projects = ctx.get(ProjectService.class);
    }

    @AfterEach
    void tearDown() { ctx.close(); }

    private static List<String> names(List<ProjectInfo> list) { return list.stream().map(ProjectInfo::name).toList(); }

    @Test
    void createsProjectsInTheConfiguredFolderWithUniqueNames() {
        ctx.settings().put(SettingKeys.RECORDING_TEMPO, 92);
        ctx.settings().put(SettingKeys.RECORDING_BEATS_PER_BAR, 3);
        assertEquals(root, projects.projectsFolder());
        Project a = projects.createProject("My Song");
        Project b = projects.createProject("My Song");
        Project odd = projects.createProject("  AC/DC: live? ");
        Project blank = projects.createProject("  ");

        assertEquals(root.resolve("My Song").toAbsolutePath().normalize(), a.folder());
        assertEquals("My Song", a.name);
        assertEquals(root.resolve("My Song 2").toAbsolutePath().normalize(), b.folder());
        assertEquals("My Song 2", b.name, "the second project of the same name is told apart in the list too");
        assertEquals("AC DC live", odd.folder().getFileName().toString(), "characters Windows forbids are removed from the folder name");
        assertEquals("AC/DC: live?", odd.name);
        assertEquals("Untitled", blank.name);
        assertEquals(92.0, a.tempo);
        assertEquals(3, a.beatsPerBar);
        for (String sub : List.of("project.json", "audio", "exports", "presets", "backups")) assertTrue(Files.exists(a.folder().resolve(sub)), sub);
        assertFalse(a.dirty());
        assertTrue(projects.current().isEmpty(), "creating does not open");
        assertEquals(4, projects.list(ProjectService.Sort.NAME, null).size());
    }

    @Test
    void openMakesTheProjectCurrentAndRemembersRecents() throws Exception {
        List<Object> events = new ArrayList<>();
        ctx.events().subscribe(ProjectService.CurrentChanged.class, events::add);
        Path a = projects.createProject("A").folder(), b = projects.createProject("B").folder(), c = projects.createProject("C").folder();
        assertTrue(projects.lastOpened().isEmpty(), "nothing has been opened yet");
        projects.open(a);
        Thread.sleep(15);
        Project open = projects.open(b);
        assertSame(open, projects.current().orElseThrow());
        assertTrue(projects.isCurrent(b));
        assertFalse(projects.isCurrent(a));
        assertEquals(2, events.size());
        assertEquals(List.of("B", "A"), names(projects.recent(5)));
        assertEquals(b, projects.lastOpened().orElseThrow());
        assertEquals(List.of("B", "A", "C"), names(projects.list(ProjectService.Sort.RECENT, null)), "recent projects first, never-opened ones after");
        Thread.sleep(15);
        projects.open(c);
        assertEquals(List.of("C"), names(projects.recent(1)));
        projects.closeCurrent();
        assertTrue(projects.current().isEmpty());
        assertEquals(4, events.size());
        assertThrows(ProjectException.class, () -> projects.open(root.resolve("does not exist")));
    }

    @Test
    void listsSortsSearchesAndToleratesFoldersDeletedOutsideTheApplication() throws Exception {
        Project alpha = projects.createProject("alpha");
        Thread.sleep(15);
        Project gamma = projects.createProject("Gamma");
        Thread.sleep(15);
        Project beta = projects.createProject("Beta");
        beta.tracks.add(new Track());
        Clip clip = new Clip();
        clip.file = "audio/x.wav";
        clip.start = 10;
        clip.length = 32.5;
        beta.tracks.get(0).clips.add(clip);
        Thread.sleep(15);
        projects.save(beta);

        assertEquals(List.of("alpha", "Beta", "Gamma"), names(projects.list(ProjectService.Sort.NAME, null)));
        assertEquals(List.of("Beta", "Gamma", "alpha"), names(projects.list(ProjectService.Sort.MODIFIED, "")));
        assertEquals(List.of("Gamma"), names(projects.list(ProjectService.Sort.NAME, " gAm ")));
        assertEquals(List.of("alpha", "Beta", "Gamma"), names(projects.list(ProjectService.Sort.NAME, "A")));
        ProjectInfo info = projects.list(ProjectService.Sort.NAME, "beta").get(0);
        assertEquals(42.5, info.lengthSeconds(), 1e-9);
        assertEquals(1, info.trackCount());
        assertEquals(beta.modified, info.modified());
        assertTrue(info.available());

        // the user deletes a project folder in Explorer
        projects.open(gamma.folder());
        ProjectStore.deleteTree(gamma.folder());
        List<ProjectInfo> after = projects.list(ProjectService.Sort.NAME, null);
        assertEquals(3, after.size(), "the entry stays visible so that the user can see what happened");
        assertFalse(after.get(2).available());
        assertTrue(projects.lastOpened().isEmpty(), "a missing project is never reopened automatically");
        assertThrows(ProjectException.class, () -> projects.open(gamma.folder()));
        assertEquals(1, projects.pruneMissing());
        assertEquals(List.of("alpha", "Beta"), names(projects.list(ProjectService.Sort.NAME, null)));
        projects.removeFromList(alpha.folder());
        // ...but a project that is still in the projects folder is found again
        assertEquals(List.of("alpha", "Beta"), names(projects.list(ProjectService.Sort.NAME, null)));
    }

    @Test
    void findsProjectsCopiedIntoTheProjectsFolderAndAddsExistingOnesFromElsewhere() throws IOException {
        Project copied = new Project();
        copied.name = "Copied In";
        ProjectStore.save(root.resolve("Copied In"), ProjectFormat.write(copied), 20);
        Files.createDirectories(root.resolve("Just a folder"));
        assertEquals(List.of("Copied In"), names(projects.list(ProjectService.Sort.NAME, null)));

        Path elsewhere = temp.resolve("usb").resolve("Band Demo");
        Project external = new Project();
        external.name = "Band Demo";
        external.tracks.add(new Track());
        ProjectStore.save(elsewhere, ProjectFormat.write(external), 20);
        ProjectInfo added = projects.addExisting(elsewhere);
        assertEquals("Band Demo", added.name());
        assertEquals(1, added.trackCount());
        assertEquals(List.of("Band Demo", "Copied In"), names(projects.list(ProjectService.Sort.NAME, null)));
        assertThrows(ProjectException.class, () -> projects.addExisting(root.resolve("Just a folder")));
    }

    @Test
    void renameMovesTheFolderAndKeepsEverythingReachable() throws IOException {
        Project p = projects.createProject("Working Title");
        projects.addAudioTrack(p, TestAudio.writeTone(temp.resolve("src").resolve("riff.wav")), "Riff");
        projects.save(p);
        Path old = p.folder();
        projects.open(old);
        Project open = projects.current().orElseThrow();
        open.tracks.get(0).name = "unsaved edit";
        open.markDirty();

        Path renamed = projects.rename(old, "Final: Mix");
        assertEquals("Final Mix", renamed.getFileName().toString());
        assertFalse(Files.exists(old));
        assertTrue(Files.isRegularFile(renamed.resolve("project.json")));
        assertEquals("Final: Mix", open.name);
        assertEquals(renamed, open.folder(), "the open project follows its folder");
        assertTrue(open.dirty(), "renaming does not silently save unsaved edits");
        Project reloaded = projects.load(renamed);
        assertEquals("Final: Mix", reloaded.name);
        assertEquals("Riff", reloaded.tracks.get(0).name);
        assertTrue(Files.isRegularFile(reloaded.resolve(reloaded.tracks.get(0).clips.get(0).file)), "relative clip paths still resolve");
        assertEquals(List.of("Final: Mix"), names(projects.list(ProjectService.Sort.NAME, null)));
        assertEquals(renamed, projects.lastOpened().orElseThrow(), "the index keeps the history of the renamed project");

        // a new name that maps to the same folder only changes the name
        assertEquals(renamed, projects.rename(renamed, "Final Mix"));
        assertEquals("Final Mix", projects.load(renamed).name);
        // a name that is taken gets a number instead of overwriting the other project
        Path other = projects.createProject("Taken").folder();
        Path second = projects.rename(renamed, "Taken");
        assertEquals("Taken 2", second.getFileName().toString());
        assertTrue(ProjectStore.isProjectFolder(other));
        assertThrows(ProjectException.class, () -> projects.rename(second, "  "));
        assertThrows(ProjectException.class, () -> projects.rename(temp.resolve("nowhere"), "x"));
    }

    @Test
    void duplicateAndSaveAsCopyTheAudio() throws IOException {
        Project p = projects.createProject("Original");
        projects.addAudioTrack(p, TestAudio.writeTone(temp.resolve("src").resolve("riff.wav")), null);
        projects.save(p);
        projects.save(p);  // creates a backup, which a copy must not inherit
        Files.writeString(p.exportsDir().resolve("mix.wav"), "export");

        Path copy = projects.duplicate(p.folder(), "Variation");
        Project q = projects.load(copy);
        assertEquals("Variation", q.name);
        assertNotEquals(p.id, q.id);
        assertEquals(p.tracks.get(0).clips.get(0).id, q.tracks.get(0).clips.get(0).id);
        Path copiedAudio = q.resolve(q.tracks.get(0).clips.get(0).file);
        assertTrue(Files.isRegularFile(copiedAudio));
        assertTrue(copiedAudio.startsWith(copy), "the copy has its own audio");
        assertEquals(0, ProjectStore.backups(copy).size());
        assertFalse(Files.exists(copy.resolve("exports").resolve("mix.wav")));
        // deleting the original leaves the copy complete
        projects.delete(p.folder());
        assertTrue(Files.isRegularFile(copiedAudio));
        assertEquals(List.of("Variation"), names(projects.list(ProjectService.Sort.NAME, null)));
        assertEquals(copy.resolveSibling("Variation copy"), projects.duplicate(copy, null));

        // save as: the open project continues in the new folder, the old folder keeps the last saved state
        projects.open(copy);
        Project open = projects.current().orElseThrow();
        open.tracks.get(0).name = "changed after the last save";
        open.markDirty();
        projects.saveAs(open, "Variation B");
        assertEquals("Variation B", open.name);
        assertEquals(copy.resolveSibling("Variation B"), open.folder());
        assertFalse(open.dirty());
        assertEquals("changed after the last save", projects.load(open.folder()).tracks.get(0).name);
        assertEquals("riff", projects.load(copy).tracks.get(0).name);
        assertTrue(Files.isRegularFile(open.resolve(open.tracks.get(0).clips.get(0).file)));
    }

    @Test
    void deleteRemovesTheFolderButOnlyProjectFolders() throws IOException {
        Project p = projects.createProject("Doomed");
        projects.open(p.folder());
        Path innocent = Files.createDirectories(temp.resolve("holiday photos"));
        Files.writeString(innocent.resolve("beach.jpg"), "not a project");
        assertThrows(ProjectException.class, () -> projects.delete(innocent));
        assertTrue(Files.exists(innocent.resolve("beach.jpg")));

        projects.delete(p.folder());
        assertFalse(Files.exists(p.folder()));
        assertTrue(projects.current().isEmpty(), "the deleted project is closed");
        assertTrue(projects.list(ProjectService.Sort.NAME, null).isEmpty());
        projects.delete(p.folder());  // already gone: just forgotten
    }

    @Test
    void addsAnAudioFileAsATrackCopyingItIntoTheProject() throws IOException {
        Project p = projects.createProject("Practice take");
        List<Object> changes = new ArrayList<>();
        ctx.events().subscribe(ProjectService.ContentChanged.class, changes::add);
        Path source = TestAudio.writeSineWav(temp.resolve("practice").resolve("take 3.wav"), 220, 0.3, 2.5, 48000, 2);

        Track backing = projects.addAudioTrack(p, source, "Backing track");
        Track take = projects.addAudioTrack(p, source, null, 1.5);
        assertEquals(2, p.tracks.size());
        assertEquals("Backing track", backing.name);
        assertEquals("take 3", take.name);
        assertNotEquals(backing.color, take.color);
        Clip c = backing.clips.get(0);
        assertEquals("audio/take 3.wav", c.file);
        assertEquals("audio/take 3 (2).wav", take.clips.get(0).file, "a second import of the same name does not overwrite the first");
        assertEquals(0.0, c.start);
        assertEquals(1.5, take.clips.get(0).start);
        assertEquals(2.5, c.length, 1e-6);
        assertEquals(2.5, c.fileDuration, 1e-6);
        assertEquals(Clip.SOURCE_IMPORT, c.source);
        assertTrue(Files.isRegularFile(p.resolve(c.file)));
        assertEquals(Files.size(source), Files.size(p.resolve(c.file)));
        assertTrue(p.dirty());
        assertEquals(2, changes.size());
        projects.save(p);
        assertEquals(2, projects.load(p.folder()).tracks.size());

        Path garbage = Files.writeString(temp.resolve("notes.wav"), "this is not audio");
        assertThrows(ProjectException.class, () -> projects.addAudioTrack(p, garbage, "x"));
        assertFalse(Files.exists(p.audioDir().resolve("notes.wav")), "an unreadable file is not left in the project");
        assertThrows(ProjectException.class, () -> projects.addAudioTrack(p, temp.resolve("missing.wav"), "x"));
        assertEquals(2, p.tracks.size());
    }

    @Test
    void importCopiesWithProgressOrKeepsTheOriginalLocation() throws IOException {
        Project p = projects.createProject("Import");
        Path source = TestAudio.writeSineWav(temp.resolve("lib").resolve("long.wav"), 110, 0.2, 30.0, 44100, 2);  // > 1 MB: several progress steps
        List<Double> progress = new ArrayList<>();
        Path copied = projects.importAudio(p, source, true, progress::add);
        assertEquals(p.audioDir().resolve("long.wav"), copied);
        assertEquals(Files.size(source), Files.size(copied));
        assertTrue(progress.size() >= 3, progress.toString());
        assertEquals(1.0, progress.get(progress.size() - 1));
        for (int i = 1; i < progress.size(); i++) assertTrue(progress.get(i) >= progress.get(i - 1));
        assertEquals("audio/long.wav", p.relativize(copied));

        Path linked = projects.importAudio(p, source, false, null);
        assertEquals(source.toAbsolutePath().normalize(), linked);
        assertTrue(Path.of(p.relativize(linked)).isAbsolute(), "a file that was not copied is referred to by its absolute path");
        assertEquals(copied, projects.importAudio(p, copied, true, null), "a file already in the project is not copied again");
        assertEquals(30.0, AudioFiles.wavDuration(copied), 1e-3);
        assertEquals(0.0, AudioFiles.wavDuration(temp.resolve("nope.wav")));
    }

    @Test
    void autosaveOffersRecoveryAndBothChoicesWork() throws IOException {
        Project p = projects.open(projects.createProject("Crash test").folder());
        assertFalse(projects.autosave(p), "nothing to autosave while the project is clean");
        Track t = new Track();
        t.name = "recorded just before the crash";
        p.tracks.add(t);
        p.markDirty();
        assertTrue(p.needsAutosave());
        assertTrue(projects.autosave(p));
        assertFalse(projects.autosave(p), "the same state is not written twice");
        assertTrue(p.dirty(), "an autosave is not a save");
        Path folder = p.folder();
        Files.setLastModifiedTime(folder.resolve("project.autosave.json"),
                FileTime.fromMillis(Files.getLastModifiedTime(folder.resolve("project.json")).toMillis() + 3000));
        assertTrue(projects.hasRecoverableAutosave(folder));

        // choice 1: open the saved version - the autosave is still there until it is discarded
        assertEquals(0, projects.open(folder).tracks.size());
        assertTrue(projects.hasRecoverableAutosave(folder));
        // choice 2: recover
        Project recovered = projects.openRecovered(folder);
        assertEquals("recorded just before the crash", recovered.tracks.get(0).name);
        assertTrue(recovered.dirty(), "recovered work still has to be saved");
        assertSame(recovered, projects.current().orElseThrow());
        projects.save(recovered);
        assertFalse(projects.hasRecoverableAutosave(folder));
        assertEquals(1, projects.load(folder).tracks.size());

        // discarding
        recovered.markDirty();
        projects.autosave(recovered);
        projects.discardAutosave(folder);
        assertFalse(Files.exists(folder.resolve("project.autosave.json")));
        assertThrows(ProjectException.class, () -> projects.openRecovered(folder));
    }
}
