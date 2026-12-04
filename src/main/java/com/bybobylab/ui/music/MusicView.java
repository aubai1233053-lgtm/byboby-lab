package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import java.util.List;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.Node;

/**
 * One page of the MUSIC workspace (All Songs, Albums, a playlist, the queue, the equalizer ...). The
 * workspace shows the page's node below a header that displays its title and subtitle, forwards the search
 * text to it and refreshes it when the library or the player changes.
 */
abstract class MusicView {

    /** What a page may ask of the workspace that hosts it. */
    interface Host {
        /** The user selected these tracks (shown in the inspector); an empty list clears the selection. */
        void selected(List<Track> tracks);

        /** Switches to another page. */
        void navigate(Route route);
    }

    /** Identifies a page; {@code playlistId} only matters for {@link Kind#PLAYLIST}. */
    record Route(Kind kind, long playlistId) {
        enum Kind { ALL_SONGS, ALBUMS, ARTISTS, GENRES, FAVORITES, RECENTLY_PLAYED, RECENTLY_ADDED, WEB_SEARCHES, PLAYLIST, QUEUE, EQUALIZER, LYRICS, STATISTICS }

        static Route of(Kind kind) { return new Route(kind, -1); }

        static Route playlist(long id) { return new Route(Kind.PLAYLIST, id); }
    }

    private final ReadOnlyStringWrapper title = new ReadOnlyStringWrapper("");
    private final ReadOnlyStringWrapper subtitle = new ReadOnlyStringWrapper("");

    /** The page content. Created once. */
    abstract Node node();

    /** Reloads what the page shows from the services. Called when the page is shown and after relevant changes. */
    abstract void refresh();

    /** Applies the header's search text. Pages without anything to search ignore it. */
    void setFilter(String query) {}

    /** Whether the search field means anything on this page. */
    boolean searchable() { return true; }

    /**
     * How many entries the page shows for the current search text, or -1 when the page cannot tell. Zero is
     * what makes the workspace offer to look the text up on the web.
     */
    int matchCount() { return -1; }

    /** The tracks "Play" should start when nothing is queued yet - normally what the page lists. */
    List<Track> playableTracks() { return List.of(); }

    /** The player moved to another track or changed between playing and paused. */
    void playbackChanged(long currentTrackId, boolean playing) {}

    /** The page became visible. */
    void shown() {}

    final ReadOnlyStringProperty titleProperty() { return title.getReadOnlyProperty(); }

    final ReadOnlyStringProperty subtitleProperty() { return subtitle.getReadOnlyProperty(); }

    final void setTitle(String text) { title.set(text); }

    final void setSubtitle(String text) { subtitle.set(text); }
}
