package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.playback.PlayQueue;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.List;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The play queue in play order: the current track is marked, a double-click jumps to an entry, entries can
 * be removed and reordered (drag and drop or the move buttons), and tracks dragged from any track list are
 * added where they are dropped.
 */
final class QueueView extends MusicView {
    private static final String ENTRY_PREFIX = "queue:";

    private final MusicUi ui;
    private final ListView<PlayQueue.Entry> list = new ListView<>();
    private final VBox root;
    private final Button up = Controls.iconButton(MusicIcons.CHEVRON_UP, "Move up", 12), down = Controls.iconButton(Icons.CHEVRON_DOWN, "Move down", 12),
            remove = Controls.iconButton(Icons.CLOSE, "Remove from the queue (Delete)", 12), clear = Controls.button("Clear upcoming", Icons.TRASH);
    private int currentIndex = -1;
    private boolean playing;

    QueueView(MusicUi ui, Host host) {
        this.ui = ui;
        setTitle("Queue");
        list.getStyleClass().add("queue-list");
        list.setCellFactory(l -> new EntryCell());
        Label empty = new Label("The queue is empty.\nDouble-click a track anywhere in the library to start playing, or use \"Add to queue\".");
        empty.setWrapText(true);
        list.setPlaceholder(empty);
        list.getSelectionModel().selectedItemProperty().addListener((o, was, entry) -> {
            host.selected(entry == null ? List.of() : List.of(entry.track()));
            updateButtons();
        });
        list.setOnKeyPressed(e -> {
            int selected = list.getSelectionModel().getSelectedIndex();
            if (selected < 0) return;
            if (e.getCode() == KeyCode.DELETE) ui.playback.removeFromQueue(selected);
            else if (e.getCode() == KeyCode.ENTER) ui.playback.jumpTo(selected);
        });
        // dropping tracks on the empty part of the list appends them
        list.setOnDragOver(e -> {
            if (e.getDragboard().hasContent(TrackActions.TRACK_IDS) && !isQueueDrag(e.getDragboard())) {
                e.acceptTransferModes(TransferMode.COPY);
                e.consume();
            }
        });
        list.setOnDragDropped(e -> {
            List<Track> tracks = ui.actions.decodeIds(e.getDragboard().getContent(TrackActions.TRACK_IDS));
            if (!tracks.isEmpty() && !isQueueDrag(e.getDragboard())) ui.playback.addToQueue(tracks);
            e.setDropCompleted(!tracks.isEmpty());
            e.consume();
        });

        up.setOnAction(e -> moveSelected(-1));
        down.setOnAction(e -> moveSelected(1));
        remove.setOnAction(e -> {
            int selected = list.getSelectionModel().getSelectedIndex();
            if (selected >= 0) ui.playback.removeFromQueue(selected);
        });
        clear.setOnAction(e -> ui.playback.clearQueue());
        Label hint = Controls.caption("Plays from top to bottom. Drag entries to reorder them.");
        HBox tools = new HBox(6, up, down, remove, clear, Controls.spacer(), hint);
        tools.setAlignment(Pos.CENTER_LEFT);
        VBox.setVgrow(list, Priority.ALWAYS);
        root = new VBox(10, tools, list);
        updateButtons();
    }

    @Override Node node() { return root; }

    @Override boolean searchable() { return false; }

    @Override
    void refresh() {
        List<PlayQueue.Entry> entries = ui.playback.queue();
        int selected = list.getSelectionModel().getSelectedIndex();
        long selectedId = selected >= 0 && selected < list.getItems().size() ? list.getItems().get(selected).id() : -1;
        currentIndex = ui.playback.currentIndex();
        playing = ui.playback.isPlaying();
        list.getItems().setAll(entries);
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id() == selectedId) {
                list.getSelectionModel().select(i);
                break;
            }
        }
        double remaining = 0;
        for (int i = Math.max(0, currentIndex); i < entries.size(); i++) remaining += entries.get(i).track().durationSeconds();
        int upcoming = currentIndex < 0 ? entries.size() : entries.size() - currentIndex - 1;
        setSubtitle(entries.isEmpty() ? "Empty" : MusicUi.count(entries.size(), "track") + "  ·  " + upcoming + " upcoming  ·  " + MusicUi.longDuration(remaining) + " left");
        updateButtons();
    }

    @Override
    void shown() {
        if (currentIndex >= 0) list.scrollTo(Math.max(0, currentIndex - 2));
    }

    @Override
    void playbackChanged(long currentTrackId, boolean nowPlaying) {
        int index = ui.playback.currentIndex();
        if (index != currentIndex || nowPlaying != playing) {
            currentIndex = index;
            playing = nowPlaying;
            list.refresh();
        }
    }

    private void updateButtons() {
        int selected = list.getSelectionModel().getSelectedIndex(), size = list.getItems().size();
        up.setDisable(selected <= 0);
        down.setDisable(selected < 0 || selected >= size - 1);
        remove.setDisable(selected < 0);
        clear.setDisable(size <= (currentIndex >= 0 ? 1 : 0));
    }

    private void moveSelected(int by) {
        int selected = list.getSelectionModel().getSelectedIndex();
        if (selected >= 0) ui.playback.moveInQueue(selected, selected + by);
    }

    private static boolean isQueueDrag(Dragboard board) { return board.hasString() && board.getString().startsWith(ENTRY_PREFIX); }

    /** One queue entry: position or playing mark, cover, title and artist, duration, remove button. */
    private final class EntryCell extends ListCell<PlayQueue.Entry> {
        private final Label number = new Label(), title = new Label(), artist = new Label(), time = new Label();
        private final ArtworkView cover = new ArtworkView(ui.artwork, 38);
        private final Button removeButton = Controls.iconButton(Icons.CLOSE, "Remove from the queue", 11);
        private final HBox box;

        EntryCell() {
            number.getStyleClass().add("queue-number");
            number.setMinWidth(30);
            number.setAlignment(Pos.CENTER_RIGHT);
            title.getStyleClass().add("queue-title");
            artist.getStyleClass().add("caption");
            time.getStyleClass().add("queue-time");
            VBox text = new VBox(1, title, artist);
            text.setAlignment(Pos.CENTER_LEFT);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            box = new HBox(12, number, cover, text, time, removeButton);
            box.setAlignment(Pos.CENTER_LEFT);
            removeButton.setOnAction(e -> ui.playback.removeFromQueue(getIndex()));

            setOnMouseClicked(e -> {
                if (!isEmpty() && e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) ui.playback.jumpTo(getIndex());
            });
            setOnContextMenuRequested(e -> {
                if (isEmpty()) return;
                int index = getIndex();
                List<Track> track = List.of(getItem().track());
                ContextMenu menu = new ContextMenu(TrackActions.item("Play from here", Icons.PLAY, () -> ui.playback.jumpTo(index)),
                        TrackActions.item("Move to top", null, () -> ui.playback.moveInQueue(index, 0)),
                        TrackActions.item("Play after the current track", Icons.NEXT, () -> {
                            int current = ui.playback.currentIndex();
                            ui.playback.moveInQueue(index, index > current ? current + 1 : current);
                        }),
                        TrackActions.item("Remove from the queue", Icons.CLOSE, () -> ui.playback.removeFromQueue(index)),
                        new SeparatorMenuItem(), ui.actions.playlistMenu(track),
                        TrackActions.item("Edit tags...", Icons.EDIT, () -> ui.actions.editTags(track)),
                        TrackActions.item("Show in Explorer", Icons.FOLDER_OPEN, () -> ui.actions.showInExplorer(track.get(0))));
                menu.show(this, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            setOnDragDetected(e -> {
                if (isEmpty()) return;
                Dragboard board = startDragAndDrop(TransferMode.MOVE);
                ClipboardContent content = new ClipboardContent();
                content.putString(ENTRY_PREFIX + getIndex());
                content.put(TrackActions.TRACK_IDS, TrackActions.encodeIds(List.of(getItem().track())));
                board.setContent(content);
                e.consume();
            });
            setOnDragOver(e -> {
                if (isEmpty()) return;
                if (isQueueDrag(e.getDragboard())) e.acceptTransferModes(TransferMode.MOVE);
                else if (e.getDragboard().hasContent(TrackActions.TRACK_IDS)) e.acceptTransferModes(TransferMode.COPY);
                e.consume();
            });
            setOnDragEntered(e -> {
                if (!isEmpty() && (isQueueDrag(e.getDragboard()) || e.getDragboard().hasContent(TrackActions.TRACK_IDS))) getStyleClass().add("drop-target");
            });
            setOnDragExited(e -> getStyleClass().remove("drop-target"));
            setOnDragDropped(e -> {
                if (isEmpty()) return;
                boolean done = false;
                Dragboard board = e.getDragboard();
                if (isQueueDrag(board)) {
                    try {
                        ui.playback.moveInQueue(Integer.parseInt(board.getString().substring(ENTRY_PREFIX.length())), getIndex());
                        done = true;
                    } catch (NumberFormatException ignored) {
                        // not a queue entry
                    }
                } else {
                    // tracks from a library list: insert them at this position
                    List<Track> tracks = ui.actions.decodeIds(board.getContent(TrackActions.TRACK_IDS));
                    if (!tracks.isEmpty()) {
                        int sizeBefore = ui.playback.queue().size();
                        ui.playback.addToQueue(tracks);
                        for (int i = 0; i < tracks.size(); i++) ui.playback.moveInQueue(sizeBefore + i, getIndex() + i);
                        done = true;
                    }
                }
                e.setDropCompleted(done);
                e.consume();
            });
        }

        @Override
        protected void updateItem(PlayQueue.Entry entry, boolean empty) {
            super.updateItem(entry, empty);
            getStyleClass().removeAll("playing", "played");
            if (empty || entry == null) {
                setGraphic(null);
                return;
            }
            Track t = entry.track();
            boolean current = getIndex() == currentIndex;
            if (current) {
                number.setText("");
                Node mark = Icons.of(playing ? Icons.VOLUME : Icons.PAUSE, 13);
                mark.getStyleClass().add("accent");
                number.setGraphic(mark);
                getStyleClass().add("playing");
            } else {
                number.setGraphic(null);
                number.setText(Integer.toString(getIndex() + 1));
                if (getIndex() < currentIndex) getStyleClass().add("played");
            }
            cover.show(t.artworkKey());
            title.setText(t.title());
            artist.setText(t.displayArtist() + (t.album().isBlank() ? "" : "  ·  " + t.album()));
            time.setText(Fx.time(t.durationSeconds()));
            setGraphic(box);
        }
    }
}
