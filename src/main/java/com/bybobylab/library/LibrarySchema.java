package com.bybobylab.library;

import com.bybobylab.database.Migration;
import java.util.List;

/**
 * The database tables of the music module (migration module name {@value #MODULE}).
 * <pre>
 *   tracks            one row per audio file (path is unique, case-insensitive as on Windows)
 *   favorites         track ids marked as favourites
 *   playlists         named playlists
 *   playlist_tracks   ordered playlist entries (a track may appear more than once)
 *   play_history      one row per recorded play: when, and how many seconds were listened to
 *   play_queue        the persistent play queue, in play order
 *   play_queue_state  single row: current queue entry and position, for resuming after a restart
 *   eq_presets        equalizer presets saved by the user
 *   web_searches      songs looked up on the web from the search field: the text, when, how often
 * </pre>
 * Every table that refers to a track cascades on delete, so removing a track from the library also removes
 * it from playlists, favourites, history and the queue.
 */
public final class LibrarySchema {
    public static final String MODULE = "library";

    private LibrarySchema() {}

    public static final List<Migration> MIGRATIONS = List.of(
            new Migration(MODULE, 1, "tracks, favourites and playlists",
                    "CREATE TABLE tracks ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "path TEXT NOT NULL COLLATE NOCASE UNIQUE, "
                            + "title TEXT NOT NULL, "
                            + "artist TEXT NOT NULL DEFAULT '', "
                            + "album TEXT NOT NULL DEFAULT '', "
                            + "album_artist TEXT NOT NULL DEFAULT '', "
                            + "genre TEXT NOT NULL DEFAULT '', "
                            + "track_number INTEGER NOT NULL DEFAULT 0, "
                            + "year INTEGER NOT NULL DEFAULT 0, "
                            + "duration REAL NOT NULL DEFAULT 0, "
                            + "artwork TEXT NOT NULL DEFAULT '', "
                            + "file_size INTEGER NOT NULL DEFAULT 0, "
                            + "file_modified INTEGER NOT NULL DEFAULT 0, "
                            + "added_at INTEGER NOT NULL, "
                            + "missing INTEGER NOT NULL DEFAULT 0)",
                    "CREATE INDEX idx_tracks_album ON tracks (album COLLATE NOCASE, track_number)",
                    "CREATE INDEX idx_tracks_artist ON tracks (artist COLLATE NOCASE)",
                    "CREATE INDEX idx_tracks_genre ON tracks (genre COLLATE NOCASE)",
                    "CREATE INDEX idx_tracks_added ON tracks (added_at)",
                    "CREATE TABLE favorites ("
                            + "track_id INTEGER PRIMARY KEY REFERENCES tracks (id) ON DELETE CASCADE, "
                            + "added_at INTEGER NOT NULL)",
                    "CREATE TABLE playlists ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "name TEXT NOT NULL COLLATE NOCASE UNIQUE, "
                            + "created_at INTEGER NOT NULL, "
                            + "updated_at INTEGER NOT NULL)",
                    "CREATE TABLE playlist_tracks ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "playlist_id INTEGER NOT NULL REFERENCES playlists (id) ON DELETE CASCADE, "
                            + "track_id INTEGER NOT NULL REFERENCES tracks (id) ON DELETE CASCADE, "
                            + "position INTEGER NOT NULL)",
                    "CREATE INDEX idx_playlist_tracks_order ON playlist_tracks (playlist_id, position)",
                    "CREATE INDEX idx_playlist_tracks_track ON playlist_tracks (track_id)"),
            new Migration(MODULE, 2, "play history and persistent queue",
                    "CREATE TABLE play_history ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "track_id INTEGER NOT NULL REFERENCES tracks (id) ON DELETE CASCADE, "
                            + "played_at INTEGER NOT NULL, "
                            + "seconds REAL NOT NULL DEFAULT 0)",
                    "CREATE INDEX idx_history_track ON play_history (track_id, played_at)",
                    "CREATE INDEX idx_history_time ON play_history (played_at)",
                    "CREATE TABLE play_queue ("
                            + "position INTEGER PRIMARY KEY, "
                            + "track_id INTEGER NOT NULL REFERENCES tracks (id) ON DELETE CASCADE)",
                    "CREATE TABLE play_queue_state ("
                            + "id INTEGER PRIMARY KEY CHECK (id = 1), "
                            + "current_index INTEGER NOT NULL DEFAULT -1, "
                            + "position_seconds REAL NOT NULL DEFAULT 0)"),
            new Migration(MODULE, 3, "equalizer presets",
                    "CREATE TABLE eq_presets ("
                            + "name TEXT PRIMARY KEY COLLATE NOCASE, "
                            + "preamp_db REAL NOT NULL DEFAULT 0, "
                            + "gains TEXT NOT NULL)"),
            new Migration(MODULE, 4, "history of web searches",
                    "CREATE TABLE web_searches ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "query TEXT NOT NULL COLLATE NOCASE UNIQUE, "
                            + "first_at INTEGER NOT NULL, "
                            + "last_at INTEGER NOT NULL, "
                            + "times INTEGER NOT NULL DEFAULT 1)",
                    "CREATE INDEX idx_web_searches_time ON web_searches (last_at)"));
}
