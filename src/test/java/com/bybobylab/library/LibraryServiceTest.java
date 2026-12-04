package com.bybobylab.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.app.AppContext;
import com.bybobylab.database.Database;
import com.bybobylab.playback.PlaybackService;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.images.ArtworkFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Schema, import, metadata, queries, favourites, editing, removal and missing-file handling of the library. */
class LibraryServiceTest {

    // ------------------------------------------------------------------ schema
    @Test
    void migrationsBuildTheSchemaStepByStepAndKeepData() {
        try (Database db = Database.inMemory()) {
            db.migrate(List.of(LibrarySchema.MIGRATIONS.get(0)));
            assertEquals(1, db.schemaVersion(LibrarySchema.MODULE));
            db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO tracks (path, title, added_at) VALUES ('C:/music/a.mp3', 'A', 1)");
                    st.executeUpdate("INSERT INTO playlists (name, created_at, updated_at) VALUES ('Mix', 1, 1)");
                    st.executeUpdate("INSERT INTO playlist_tracks (playlist_id, track_id, position) VALUES (1, 1, 0)");
                }
            });
            db.migrate(LibrarySchema.MIGRATIONS);
            db.migrate(LibrarySchema.MIGRATIONS);  // idempotent
            assertEquals(4, db.schemaVersion(LibrarySchema.MODULE));
            List<String> tables = db.read(c -> {
                List<String> names = new ArrayList<>();
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
                    while (rs.next()) names.add(rs.getString(1));
                }
                return names;
            });
            assertTrue(tables.containsAll(List.of("tracks", "favorites", "playlists", "playlist_tracks", "play_history", "play_queue", "play_queue_state", "eq_presets", "web_searches")), tables.toString());
            assertEquals(1, count(db, "SELECT COUNT(*) FROM tracks WHERE title = 'A'"));
        }
    }

    @Test
    void schemaEnforcesUniquePathsAndCascades() {
        try (Database db = Database.inMemory()) {
            db.migrate(LibrarySchema.MIGRATIONS);
            db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO tracks (path, title, added_at) VALUES ('C:/Music/a.mp3', 'A', 1)");
                    st.executeUpdate("INSERT INTO favorites (track_id, added_at) VALUES (1, 1)");
                    st.executeUpdate("INSERT INTO playlists (name, created_at, updated_at) VALUES ('Mix', 1, 1)");
                    st.executeUpdate("INSERT INTO playlist_tracks (playlist_id, track_id, position) VALUES (1, 1, 0)");
                    st.executeUpdate("INSERT INTO play_history (track_id, played_at, seconds) VALUES (1, 5, 30)");
                    st.executeUpdate("INSERT INTO play_queue (position, track_id) VALUES (0, 1)");
                }
            });
            // the same file in different letter case is the same file on Windows
            assertThrows(RuntimeException.class, () -> db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO tracks (path, title, added_at) VALUES ('c:/music/A.MP3', 'dup', 1)");
                }
            }));
            // a favourite, playlist entry, history row or queue entry cannot refer to a track that does not exist
            assertThrows(RuntimeException.class, () -> db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO favorites (track_id, added_at) VALUES (99, 1)");
                }
            }));
            db.write(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("DELETE FROM tracks WHERE id = 1");
                }
            });
            for (String table : List.of("favorites", "playlist_tracks", "play_history", "play_queue")) assertEquals(0, count(db, "SELECT COUNT(*) FROM " + table), table);
            assertEquals(1, count(db, "SELECT COUNT(*) FROM playlists"));
        }
    }

    private static int count(Database db, String sql) {
        return db.read(c -> {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    // ------------------------------------------------------------------ import
    @Test
    void importsFilesAndFoldersRecursivelyWithTags(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            f.taggedTone("Artist A/First/01.wav", "Opening", "Artist A", "First", "Rock", 1, 2019);
            f.taggedTone("Artist A/First/02.wav", "Second Song", "Artist A", "First", "Rock", 2, 2019);
            f.taggedTone("Artist B/Deep/Nested/x.wav", "Blue Note", "Artist B", "Nights", "Jazz", 7, 2001);
            Path single = f.taggedTone("loose/single.wav", "Loose One", "Artist C", "", "Pop", 0, 0);
            Files.writeString(f.musicFolder().resolve("Artist A/First/notes.txt"), "not audio");

            List<ImportJob.Progress> progress = new CopyOnWriteArrayList<>();
            ImportJob job = f.library.startImport(List.of(f.musicFolder().resolve("Artist A"), f.musicFolder().resolve("Artist B"), single), progress::add);
            ImportJob.Result result = job.future().get(30, TimeUnit.SECONDS);

            assertEquals(4, result.added());
            assertEquals(0, result.failed());
            assertFalse(result.cancelled());
            assertEquals(4, result.trackIds().size());
            assertEquals(4, f.library.allTracks().size());
            assertTrue(progress.stream().anyMatch(p -> p.phase() == ImportJob.Phase.SCANNING));
            assertTrue(progress.stream().anyMatch(p -> p.phase() == ImportJob.Phase.READING && p.total() == 4));
            assertEquals(ImportJob.Phase.FINISHED, progress.get(progress.size() - 1).phase());

            Track blue = f.library.search("blue note").get(0);
            assertEquals("Blue Note", blue.title());
            assertEquals("Artist B", blue.artist());
            assertEquals("Nights", blue.album());
            assertEquals("Jazz", blue.genre());
            assertEquals(7, blue.trackNumber());
            assertEquals(2001, blue.year());
            assertEquals(1.0, blue.durationSeconds(), 0.05);
            assertTrue(blue.path().isAbsolute());
            assertFalse(blue.favorite());
            assertEquals(blue, f.library.track(blue.id()).orElseThrow());
            assertEquals(blue, f.library.trackByPath(blue.path()).orElseThrow());
            assertTrue(f.library.trackByPath(dir.resolve("nope.wav")).isEmpty());
            // library order: artist, album, track number
            assertEquals(List.of("Opening", "Second Song", "Blue Note", "Loose One"), f.library.allTracks().stream().map(Track::title).toList());
        }
    }

    @Test
    void importingTheSamePathAgainUpdatesInsteadOfDuplicating(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Path file = f.taggedTone("a/song.wav", "Old Title", "Someone", "Record", "Rock", 3, 1999);
            assertEquals(1, f.importPaths(file).added());
            long id = f.library.allTracks().get(0).id();
            f.library.setFavorite(id, true);

            ImportJob.Result again = f.importPaths(file);  // nothing changed on disk
            assertEquals(0, again.added());
            assertEquals(1, again.unchanged());

            MetadataWriter.write(file, new TrackTags("New Title", "Someone", "Record", "", "Blues", 4, 2005));
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
            ImportJob.Result changed = f.importPaths(file.getParent());
            assertEquals(0, changed.added());
            assertEquals(1, changed.updated());
            assertEquals(1, f.library.allTracks().size());
            Track t = f.library.track(id).orElseThrow();
            assertEquals("New Title", t.title());
            assertEquals("Blues", t.genre());
            assertEquals(4, t.trackNumber());
            assertTrue(t.favorite(), "an update keeps the favourite");
        }
    }

    @Test
    void fallsBackToTheFileNameWhenThereAreNoTags(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            f.tone("plain/The Band - Long Road.wav");
            f.tone("plain/03 - Third_Track.wav");
            f.tone("plain/justaname.wav");
            assertEquals(3, f.importPaths(f.musicFolder()).added());
            Track road = f.library.search("long road").get(0);
            assertEquals("Long Road", road.title());
            assertEquals("The Band", road.artist());
            assertEquals(1.0, road.durationSeconds(), 0.05);
            Track third = f.library.search("third").get(0);
            assertEquals("Third Track", third.title());
            assertEquals(3, third.trackNumber());
            Track name = f.library.search("justaname").get(0);
            assertEquals("justaname", name.title());
            assertEquals("", name.artist());
            assertEquals(Track.UNKNOWN_ARTIST, name.displayArtist());
            assertEquals(Track.UNKNOWN_ALBUM, name.displayAlbum());
        }
    }

    @Test
    void fileNameParserUnderstandsCommonLayouts() {
        assertEquals(new TrackTags("Title", "Artist", "", "", "", 0, 0), FileNameParser.parse(Path.of("Artist - Title.mp3")));
        assertEquals(new TrackTags("Title", "", "", "", "", 7, 0), FileNameParser.parse(Path.of("07 Title.flac")));
        assertEquals(new TrackTags("Title", "Artist", "", "", "", 7, 0), FileNameParser.parse(Path.of("07. Artist - Title.ogg")));
        assertEquals(new TrackTags("Title - Live", "Artist", "Album", "", "", 12, 0), FileNameParser.parse(Path.of("Artist - Album - 12 - Title - Live.m4a")));
        assertEquals(new TrackTags("21 Guns", "", "", "", "", 0, 0), FileNameParser.parse(Path.of("21 Guns.mp3")));
        assertEquals(new TrackTags("no extension", "", "", "", "", 0, 0), FileNameParser.parse(Path.of("no_extension")));
        assertEquals("flac", FileNameParser.extension(Path.of("x/Y.FLAC")));
        assertTrue(MetadataReader.isSupported(Path.of("a.AIF")));
        assertFalse(MetadataReader.isSupported(Path.of("a.txt")));
        assertEquals(7, MetadataReader.leadingInt("07/12"));
        assertEquals(2019, MetadataReader.year("2019-05-01"));
        assertEquals(0, MetadataReader.year("unknown"));
    }

    @Test
    void unreadableMissingAndUnsupportedFilesAreReportedNotImported(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Path good = f.tone("mix/good.wav");
            Path garbage = Files.write(f.musicFolder().resolve("mix/broken.mp3"), "this is not audio at all".getBytes());
            Path empty = Files.write(f.musicFolder().resolve("mix/empty.flac"), new byte[0]);
            Path text = Files.writeString(f.musicFolder().resolve("mix/readme.txt"), "hello");
            Path missing = f.musicFolder().resolve("mix/missing.wav");

            ImportJob.Result result = f.importPaths(good, garbage, empty, text, missing);
            assertEquals(1, result.added());
            assertEquals(4, result.failed());
            assertEquals(4, result.errors().size());
            assertTrue(result.errors().stream().anyMatch(e -> e.contains("broken.mp3")), result.errors().toString());
            assertTrue(result.errors().stream().anyMatch(e -> e.contains("empty")), result.errors().toString());
            assertTrue(result.errors().stream().anyMatch(e -> e.contains("Unsupported file type: readme.txt")), result.errors().toString());
            assertTrue(result.errors().stream().anyMatch(e -> e.contains("File not found")), result.errors().toString());
            assertEquals(1, f.library.allTracks().size());
            assertTrue(result.summary().contains("1 track added"));
        }
    }

    @Test
    void cancelledImportKeepsWhatWasDone(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            for (int i = 0; i < 12; i++) f.tone("many/" + i + ".wav");
            ImportJob[] job = new ImportJob[1];
            job[0] = f.library.startImport(List.of(f.musicFolder()), p -> {
                if (p.phase() == ImportJob.Phase.READING && p.done() == 5 && job[0] != null) job[0].cancel();
            });
            ImportJob.Result result = job[0].future().get(30, TimeUnit.SECONDS);
            assertTrue(result.cancelled());
            assertTrue(result.added() >= 5 && result.added() < 12, "added " + result.added());
            assertEquals(result.added(), f.library.allTracks().size());
        }
    }

    @Test
    void artworkIsExtractedOncePerAlbum(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Path first = f.taggedTone("art/01.wav", "One", "Painter", "Gallery", "Pop", 1, 2020);
            f.taggedTone("art/02.wav", "Two", "Painter", "Gallery", "Pop", 2, 2020);
            Path png = dir.resolve("cover-source.png");
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
            AudioFile audio = AudioFileIO.read(first.toFile());
            Tag tag = audio.getTagOrCreateAndSetDefault();
            tag.setField(ArtworkFactory.createArtworkFromFile(png.toFile()));
            audio.commit();
            // a third album only has a cover image lying in its folder
            f.taggedTone("folderart/01.wav", "Three", "Painter", "Sketches", "Pop", 1, 2021);
            Files.copy(png, f.musicFolder().resolve("folderart/cover.png"));
            f.tone("noart/04.wav");

            f.importPaths(f.musicFolder());
            Track one = f.library.search("One").get(0), two = f.library.search("Two").get(0), three = f.library.search("Three").get(0);
            assertFalse(one.artworkKey().isEmpty());
            assertEquals(one.artworkKey(), two.artworkKey(), "tracks of an album share one cached image");
            assertTrue(f.library.artworkFile(one).isPresent());
            assertFalse(three.artworkKey().isEmpty());
            assertFalse(three.artworkKey().equals(one.artworkKey()));
            assertTrue(f.library.artworkFile(f.library.search("04").get(0)).isEmpty());
            try (var files = Files.list(dir.resolve("artwork"))) {
                assertEquals(2, files.filter(p -> p.toString().endsWith(".png")).count());
            }
            assertEquals("png", ArtworkCache.imageType(Files.readAllBytes(png)));
            assertEquals("", ArtworkCache.imageType("definitely not an image".getBytes()));
        }
    }

    // ------------------------------------------------------------------ queries
    @Test
    void searchAlbumsArtistsGenresAndRecentLists(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            f.taggedTone("q/1.wav", "Sunrise", "Alpha", "Dawn", "Ambient", 1, 2010);
            f.taggedTone("q/2.wav", "Noon", "Alpha", "Dawn", "Ambient", 2, 2011);
            f.taggedTone("q/3.wav", "Storm Front", "Beta", "Weather", "Rock", 1, 2015);
            f.taggedTone("q/4.wav", "Untitled Jam", "beta", "", "", 0, 0);
            f.importPaths(f.musicFolder());

            assertEquals(4, f.library.search("").size());
            assertEquals(4, f.library.search(null).size());
            assertEquals(List.of("Sunrise"), titles(f.library.search("SUNRISE")));
            assertEquals(List.of("Noon", "Sunrise"), sorted(titles(f.library.search("alpha dawn"))));   // every word must match somewhere
            assertEquals(List.of("Storm Front"), titles(f.library.search("rock")));                     // genre
            assertEquals(List.of("Storm Front"), titles(f.library.search("weather beta")));             // album + artist
            assertTrue(f.library.search("alpha rock").isEmpty());

            List<Album> albums = f.library.albums();
            assertEquals(List.of("Dawn", Track.UNKNOWN_ALBUM, "Weather"), albums.stream().map(Album::title).toList());
            Album dawn = albums.get(0);
            assertEquals("Alpha", dawn.artist());
            assertEquals(2, dawn.trackCount());
            assertEquals(2011, dawn.year());
            assertEquals(2.0, dawn.totalSeconds(), 0.1);
            assertEquals(List.of("Sunrise", "Noon"), titles(dawn.tracks()));

            List<TrackGroup> artists = f.library.artists();
            assertEquals(List.of("Alpha", "Beta"), artists.stream().map(TrackGroup::name).toList());  // "Beta" and "beta" are one artist
            assertEquals(2, artists.get(1).trackCount());
            assertEquals(2, artists.get(1).albumCount());
            assertEquals(List.of("Ambient", "Rock", Track.UNKNOWN_GENRE), f.library.genres().stream().map(TrackGroup::name).toList());

            assertEquals(4, f.library.recentlyAdded(10).size());
            assertEquals(2, f.library.recentlyAdded(2).size());
            assertTrue(f.library.recentlyPlayed(10).isEmpty());
            Track noon = f.library.search("noon").get(0), storm = f.library.search("storm").get(0);
            f.history.recordPlay(noon.id(), 1000, 40);
            f.history.recordPlay(storm.id(), 2000, 40);
            f.history.recordPlay(noon.id(), 3000, 40);
            assertEquals(List.of("Noon", "Storm Front"), titles(f.library.recentlyPlayed(10)));
            assertEquals(2, f.library.track(noon.id()).orElseThrow().playCount());
            assertEquals(3000, f.library.track(noon.id()).orElseThrow().lastPlayedAt());
        }
    }

    @Test
    void favouritesAreStoredAndAnnounced(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            List<LibraryService.LibraryChanged.Kind> seen = new ArrayList<>();
            f.events.subscribe(LibraryService.LibraryChanged.class, e -> seen.add(e.kind()));
            f.library.setFavorite(songs.get(1).id(), true);
            f.library.setFavorite(songs.get(1).id(), true);  // no change, no event
            f.library.setFavorite(songs.get(2).id(), true);
            assertEquals(List.of("Song 2", "Song 3"), titles(f.library.favorites()));
            f.library.setFavorite(songs.get(2).id(), false);
            assertEquals(List.of("Song 2"), titles(f.library.favorites()));
            assertEquals(3, seen.stream().filter(k -> k == LibraryService.LibraryChanged.Kind.FAVORITES).count());
            // a second service on the same database sees the stored state
            LibraryService reopened = new LibraryService(f.db, f.engine, dir.resolve("artwork"), f.io, f.events);
            assertEquals(List.of("Song 2"), titles(reopened.favorites()));
        }
    }

    // ------------------------------------------------------------------ editing, removal, missing files
    @Test
    void editingTagsWritesTheFileAndTheDatabase(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Track song = f.songs(1).get(0);
            LibraryService.EditResult result = f.library.editTags(song.id(), new TrackTags("Renamed", "New Artist", "New Album", "Various", "Funk", 9, 1984));
            assertTrue(result.file().written(), result.file().problem());
            assertEquals("Renamed", result.track().title());
            Track stored = f.library.track(song.id()).orElseThrow();
            assertEquals("New Artist", stored.artist());
            assertEquals("Various", stored.albumArtist());
            assertEquals("Funk", stored.genre());
            assertEquals(9, stored.trackNumber());
            assertEquals(1984, stored.year());
            // the file itself carries the new tags
            TrackMetadata onDisk = new MetadataReader(f.engine).read(song.path());
            assertTrue(onDisk.fromTags());
            assertEquals("Renamed", onDisk.tags().title());
            assertEquals("New Album", onDisk.tags().album());
            assertEquals(1984, onDisk.tags().year());
            // and a re-import does not see a changed file
            assertEquals(1, f.importPaths(song.path()).unchanged());
            // a blank title falls back to the file name instead of leaving the track nameless
            assertEquals("01", f.library.editTags(song.id(), new TrackTags(" ", "", "", "", "", 0, 0)).track().title());
            assertThrows(IllegalArgumentException.class, () -> f.library.editTags(123456, stored.tags()));
        }
    }

    @Test
    void tagsThatCannotBeWrittenAreReportedButTheLibraryIsUpdated(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            Track song = f.songs(1).get(0);
            Files.delete(song.path());
            LibraryService.EditResult gone = f.library.editTags(song.id(), new TrackTags("Still Edited", "X", "", "", "", 0, 0));
            assertFalse(gone.file().written());
            assertTrue(gone.file().problem().contains("no longer exists"), gone.file().problem());
            assertEquals("Still Edited", f.library.track(song.id()).orElseThrow().title());

            Path aac = Files.write(dir.resolve("raw.aac"), new byte[64]);
            MetadataWriter.Result raw = MetadataWriter.write(aac, new TrackTags("T", "", "", "", "", 0, 0));
            assertFalse(raw.written());
            assertTrue(raw.problem().contains("AAC"));
            Path broken = Files.write(dir.resolve("broken.mp3"), "garbage".getBytes());
            assertFalse(MetadataWriter.write(broken, new TrackTags("T", "", "", "", "", 0, 0)).written());
        }
    }

    @Test
    void removingTracksLeavesTheFilesAndCleansUpReferences(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            Playlist mix = f.playlists.create("Mix");
            f.playlists.addTracks(mix.id(), songs.stream().map(Track::id).toList());
            f.library.setFavorite(songs.get(0).id(), true);
            f.history.recordPlay(songs.get(0).id(), 10, 40);

            f.library.removeTracks(List.of(songs.get(0).id(), songs.get(1).id()));
            assertEquals(List.of("Song 3"), titles(f.library.allTracks()));
            assertTrue(Files.exists(songs.get(0).path()), "removing from the library must not delete the file");
            assertEquals(List.of("Song 3"), titles(f.playlists.tracks(mix.id())));
            assertTrue(f.library.favorites().isEmpty());
            assertTrue(f.library.track(songs.get(0).id()).isEmpty());
            assertEquals(0, f.history.statistics(0).plays());
        }
    }

    @Test
    void missingFilesAreDetectedAndRecovered(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            assertEquals(0, f.library.detectMissingFiles());
            Path moved = dir.resolve("moved.wav");
            Files.move(songs.get(1).path(), moved);
            assertEquals(1, f.library.detectMissingFiles());
            assertEquals(List.of("Song 2"), titles(f.library.missingTracks()));
            assertTrue(f.library.track(songs.get(1).id()).orElseThrow().missing());
            Files.move(moved, songs.get(1).path());
            assertEquals(0, f.library.detectMissingFiles());
            assertTrue(f.library.missingTracks().isEmpty());
            // an import of the unchanged file also clears the flag
            f.library.markMissing(songs.get(0).id(), true);
            f.importPaths(songs.get(0).path());
            assertFalse(f.library.track(songs.get(0).id()).orElseThrow().missing());
        }
    }

    // ------------------------------------------------------------------ lyrics
    @Test
    void lyricsComeFromLrcThenTxtThenTag(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> songs = f.songs(3);
            Path folder = songs.get(0).path().getParent();
            Files.writeString(folder.resolve("01.lrc"), "[00:01.00]first\n[00:02.50]second\n");
            Files.writeString(folder.resolve("01.txt"), "ignored because the lrc wins");
            Files.writeString(folder.resolve("02.txt"), "plain one\nplain two\n");
            Lyrics synced = f.library.lyrics(songs.get(0));
            assertTrue(synced.synced());
            assertEquals("01.lrc", synced.source());
            assertEquals(2, synced.lines().size());
            Lyrics plain = f.library.lyrics(songs.get(1));
            assertFalse(plain.synced());
            assertEquals(List.of("plain one", "plain two"), plain.lines().stream().map(Lyrics.Line::text).toList());
            assertTrue(f.library.lyrics(songs.get(2)).isEmpty());

            AudioFile audio = AudioFileIO.read(songs.get(2).path().toFile());
            audio.getTagOrCreateAndSetDefault().setField(FieldKey.LYRICS, "embedded words\nsecond line");
            audio.commit();
            Lyrics embedded = f.library.lyrics(songs.get(2));
            assertEquals("embedded tag", embedded.source());
            assertEquals("embedded words", embedded.lines().get(0).text());
        }
    }

    // ------------------------------------------------------------------ module wiring
    @Test
    void moduleRegistersItsServicesAndRestoresNothingByItself(@TempDir Path dir) throws Exception {
        try (AppContext ctx = AppContext.forTests(dir, List.of(new LibraryModule()))) {
            assertEquals(4, ctx.database().schemaVersion(LibrarySchema.MODULE));
            assertTrue(ctx.find(WebSearchService.class).isPresent());
            LibraryService library = ctx.get(LibraryService.class);
            PlaybackService playback = ctx.get(PlaybackService.class);
            assertTrue(ctx.find(PlaylistService.class).isPresent());
            assertTrue(library.allTracks().isEmpty());
            assertTrue(playback.current().isEmpty());
            assertFalse(Files.exists(dir.resolve("demo-music")), "demo content must only appear in demo mode");

            Path file = com.bybobylab.testutil.TestAudio.writeTone(dir.resolve("m/Somebody - Tune.wav"));
            assertEquals(1, library.importPaths(List.of(file)).get(30, TimeUnit.SECONDS).added());
            List<String> messages = new CopyOnWriteArrayList<>();
            playback.addMessageListener(messages::add);
            playback.playNow(library.allTracks(), 0);
            // the test context has no audio: playing must say so instead of failing silently
            assertEquals(1, messages.size());
            assertTrue(messages.get(0).contains("audio engine is not available"), messages.get(0));
            assertEquals("Tune", playback.current().orElseThrow().title());
            assertFalse(playback.isPlaying());
        }
    }

    private static List<String> titles(List<Track> tracks) { return tracks.stream().map(Track::title).toList(); }

    private static List<String> sorted(List<String> values) { return values.stream().sorted().toList(); }
}
