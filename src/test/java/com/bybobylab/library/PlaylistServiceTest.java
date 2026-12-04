package com.bybobylab.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Playlists: create, rename, delete, add, remove, reorder - and that all of it is persisted. */
class PlaylistServiceTest {

    @Test
    void createRenameDelete(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<LibraryService.LibraryChanged.Kind> seen = new ArrayList<>();
            f.events.subscribe(LibraryService.LibraryChanged.class, e -> seen.add(e.kind()));
            Playlist road = f.playlists.create("  Road Trip ");
            Playlist gym = f.playlists.create("Gym");
            assertEquals("Road Trip", road.name());
            assertEquals(List.of("Gym", "Road Trip"), names(f));
            assertThrows(IllegalArgumentException.class, () -> f.playlists.create("road trip"), "names are unique regardless of case");
            assertThrows(IllegalArgumentException.class, () -> f.playlists.create("   "));
            assertThrows(IllegalArgumentException.class, () -> f.playlists.rename(gym.id(), "ROAD TRIP"));

            f.playlists.rename(gym.id(), "Workout");
            f.playlists.rename(road.id(), "road trip");  // changing only the case of its own name is fine
            assertEquals(List.of("road trip", "Workout"), names(f));
            assertEquals(road.id(), f.playlists.findByName("ROAD TRIP").orElseThrow().id());

            f.playlists.delete(road.id());
            assertEquals(List.of("Workout"), names(f));
            assertTrue(f.playlists.playlist(road.id()).isEmpty());
            assertTrue(seen.stream().allMatch(k -> k == LibraryService.LibraryChanged.Kind.PLAYLISTS));
            assertEquals(5, seen.size());
        }
    }

    @Test
    void entriesKeepTheirOrderThroughAddRemoveAndMove(@TempDir Path dir) throws Exception {
        try (MusicFixture f = new MusicFixture(dir)) {
            List<Track> s = f.songs(5);
            long id = f.playlists.create("Order").id();
            f.playlists.addTracks(id, List.of(s.get(2).id(), s.get(0).id(), s.get(4).id()));
            f.playlists.addTracks(id, List.of(s.get(0).id(), s.get(1).id()));  // the same track may appear twice
            assertEquals(List.of("Song 3", "Song 1", "Song 5", "Song 1", "Song 2"), titles(f, id));
            Playlist info = f.playlists.playlist(id).orElseThrow();
            assertEquals(5, info.trackCount());
            assertEquals(5.0, info.totalSeconds(), 0.3);

            List<Playlist.Entry> entries = f.playlists.entries(id);
            assertEquals(List.of(0, 1, 2, 3, 4), entries.stream().map(Playlist.Entry::position).toList());
            f.playlists.removeEntries(id, List.of(entries.get(1).entryId()));  // only the first "Song 1"
            assertEquals(List.of("Song 3", "Song 5", "Song 1", "Song 2"), titles(f, id));

            f.playlists.move(id, 3, 0);     // last to the top
            assertEquals(List.of("Song 2", "Song 3", "Song 5", "Song 1"), titles(f, id));
            f.playlists.move(id, 0, 2);     // down two places
            assertEquals(List.of("Song 3", "Song 5", "Song 2", "Song 1"), titles(f, id));
            f.playlists.move(id, 1, 99);    // clamped to the end
            assertEquals(List.of("Song 3", "Song 2", "Song 1", "Song 5"), titles(f, id));
            f.playlists.move(id, 7, 0);     // invalid source: nothing happens
            f.playlists.move(id, 2, 2);
            assertEquals(List.of("Song 3", "Song 2", "Song 1", "Song 5"), titles(f, id));
            assertEquals(List.of(0, 1, 2, 3), f.playlists.entries(id).stream().map(Playlist.Entry::position).toList());

            // everything above was stored: a fresh pair of services reads the same playlist
            LibraryService library = new LibraryService(f.db, f.engine, dir.resolve("artwork"), f.io, f.events);
            PlaylistService reopened = new PlaylistService(f.db, library);
            assertEquals(List.of("Song 3", "Song 2", "Song 1", "Song 5"), reopened.tracks(id).stream().map(Track::title).toList());

            // deleting the playlist removes its entries but not the tracks
            f.playlists.delete(id);
            assertTrue(f.playlists.entries(id).isEmpty());
            assertEquals(5, f.library.allTracks().size());
        }
    }

    private static List<String> names(MusicFixture f) { return f.playlists.playlists().stream().map(Playlist::name).toList(); }

    private static List<String> titles(MusicFixture f, long playlistId) { return f.playlists.tracks(playlistId).stream().map(Track::title).toList(); }
}
