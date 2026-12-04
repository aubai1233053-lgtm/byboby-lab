package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import java.util.List;
import java.util.function.Supplier;
import javafx.scene.Node;

/** A page that is simply a list of tracks: All Songs, Favorites, Recently Played, Recently Added. */
final class TrackListView extends MusicView {
    private final Supplier<List<Track>> source;
    private final TrackTable table;

    /**
     * @param source      supplies the tracks from the library's in-memory snapshot (cheap; called on the JavaFX thread)
     * @param placeholder shown while the list is empty
     */
    TrackListView(MusicUi ui, Host host, String title, Supplier<List<Track>> source, Node placeholder) {
        this.source = source;
        this.table = new TrackTable(ui);
        setTitle(title);
        table.setEmptyPlaceholder(placeholder);
        table.setSelectionListener(host::selected);
    }

    @Override Node node() { return table; }

    @Override
    void refresh() {
        table.setTracks(source.get());
        updateSubtitle();
    }

    @Override
    void setFilter(String query) {
        table.setFilter(query);
        updateSubtitle();
    }

    @Override int matchCount() { return table.shownCount(); }

    @Override List<Track> playableTracks() { return table.shownTracks(); }

    @Override void playbackChanged(long currentTrackId, boolean playing) { table.setPlaying(currentTrackId, playing); }

    /** Selects a track and scrolls to it. */
    void reveal(long trackId) { table.reveal(trackId); }

    private void updateSubtitle() { setSubtitle(MusicUi.summary(table.shownCount(), table.shownSeconds())); }
}
