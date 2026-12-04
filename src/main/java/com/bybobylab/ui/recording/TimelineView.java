package com.bybobylab.ui.recording;

import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.projects.AudioFiles;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.Studio;
import com.bybobylab.recording.WaveformCache.Waveform;
import com.bybobylab.timeline.SessionBuilder;
import com.bybobylab.timeline.TimeGrid;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

/**
 * The multitrack timeline: track headers on the left, and on a canvas the ruler (bars and time, with the
 * loop region), the track lanes with their clips and real waveforms, the time selection and the playhead.
 *
 * <p>Mouse: drag a clip to move it (also to another track), drag its edges to trim, click with the split
 * tool to cut; drag in an empty lane to select a time range; in the ruler the upper band sets the loop region
 * and the lower band moves the playhead. Wheel scrolls, Ctrl+wheel zooms around the pointer. Audio files
 * dropped from Explorer are imported at the drop position. All edits go through the {@link Timeline}.
 *
 * <p>Only what is visible is drawn; the static picture is repainted when something changed, the playhead
 * lives on an overlay canvas that is updated every frame.
 */
final class TimelineView extends Region {
    static final double HEADER_WIDTH = 236, RULER_HEIGHT = 40, RULER_SPLIT = 20, TRACK_HEIGHT = 72;
    private static final double MIN_ZOOM = 2.0, MAX_ZOOM = 1600.0, EDGE = 6.0, BAR = 11.0, LEAD_IN = 10.0;
    private static final Font MONO = Font.font(Theme.FONT_MONO, 10.5), SMALL = Font.font(Theme.FONT_UI, FontWeight.SEMI_BOLD, 10.5),
            TINY = Font.font(Theme.FONT_UI, FontWeight.BOLD, 9.0);
    private static final Color LANE_A = Color.web("#090c10"), LANE_B = Color.web("#0b0e13"), LANE_SELECTED = Color.web("#0f1620"),
            GRID_BAR = Color.web("#1b232e"), GRID_BEAT = Color.web("#12171e"), RULER_TOP = Color.web("#171c24"), RULER_BOTTOM = Color.web("#0e1116");

    private enum Drag { NONE, SEEK, LOOP_NEW, LOOP_START, LOOP_END, MOVE, TRIM_START, TRIM_END, RANGE }

    private record Hit(Track track, Clip clip, double x0, double x1) {}

    private final StudioUi ui;
    private final Canvas canvas = new Canvas(), overlay = new Canvas();
    private final Pane headerViewport = new Pane();
    private final VBox headerBox = new VBox();
    private final HBox corner = new HBox(6);
    private final ScrollBar hbar = new ScrollBar(), vbar = new ScrollBar();
    private final Label countIn = new Label();
    private final Label empty = new Label("Add a track, then record or drop audio files here");
    private final Map<String, TrackHeader> headers = new LinkedHashMap<>();
    private final float[] minMax = new float[2];

    private Timeline timeline;
    private Runnable unsubscribe = () -> { };
    private double pxPerSecond = 56.0, scrollSeconds, scrollY;
    private boolean dirty = true, overlayDirty = true, splitTool, syncingBars, fitPending;
    private double lastPosition = -1;
    private int lastRecordState = -1;
    private double recordFrom = -1;
    // gesture state
    private Drag drag = Drag.NONE;
    private String dragClip;
    private double dragAnchor, dragGrab, dragLastX, dragLastY;
    private boolean dragMoved;
    private ContextMenu menu;

    TimelineView(StudioUi ui) {
        this.ui = ui;
        getStyleClass().add("rec-timeline");
        overlay.setMouseTransparent(true);
        headerViewport.getChildren().add(headerBox);
        headerViewport.getStyleClass().add("rec-header-column");
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(headerViewport.widthProperty());
        clip.heightProperty().bind(headerViewport.heightProperty());
        headerViewport.setClip(clip);

        Label tracksLabel = Controls.heading("Tracks");
        Button add = Controls.iconButton(Icons.PLUS, "Add an audio track", 13);
        add.setOnAction(e -> ui.addTrack());
        corner.getChildren().addAll(tracksLabel, Controls.spacer(), add);
        corner.getStyleClass().add("rec-corner");
        corner.setAlignment(Pos.CENTER_LEFT);

        hbar.setOrientation(Orientation.HORIZONTAL);
        vbar.setOrientation(Orientation.VERTICAL);
        hbar.valueProperty().addListener((o, a, v) -> {
            if (!syncingBars) {
                scrollSeconds = v.doubleValue();
                redraw();
            }
        });
        vbar.valueProperty().addListener((o, a, v) -> {
            if (!syncingBars) {
                scrollY = v.doubleValue();
                headerBox.setTranslateY(-scrollY);
                redraw();
            }
        });
        countIn.getStyleClass().add("rec-count-in");
        countIn.setMouseTransparent(true);
        countIn.setVisible(false);
        empty.getStyleClass().add("placeholder-text");
        empty.setMouseTransparent(true);
        getChildren().addAll(canvas, overlay, headerViewport, corner, hbar, vbar, empty, countIn);

        canvas.setOnMousePressed(this::pressed);
        canvas.setOnMouseDragged(this::dragged);
        canvas.setOnMouseReleased(this::released);
        canvas.setOnMouseMoved(this::moved);
        canvas.setOnScroll(this::scrolled);
        headerViewport.setOnScroll(e -> {
            scrollVertically(-e.getDeltaY());
            e.consume();
        });
        canvas.setOnDragOver(e -> {
            if (timeline != null && e.getDragboard().hasFiles() && e.getDragboard().getFiles().stream().anyMatch(f -> AudioFiles.isAudioFile(f.toPath()))) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        canvas.setOnDragDropped(e -> {
            boolean ok = false;
            if (timeline != null && e.getDragboard().hasFiles()) {
                List<Path> files = new ArrayList<>();
                for (File f : e.getDragboard().getFiles()) files.add(f.toPath());
                Track target = trackAt(e.getY());
                double at = timeline.snap(timeAt(e.getX()));
                // importing shows dialogs on failure: let the drag gesture finish first
                Platform.runLater(() -> ui.importFiles(files, target == null ? null : target.id, at));
                ok = true;
            }
            e.setDropCompleted(ok);
            e.consume();
        });
        ui.waveforms.addListener(() -> Platform.runLater(this::redraw));
        ui.clock.whileShowing(this, this::frame);
    }

    // ------------------------------------------------------------------ binding
    /** Shows another project's timeline (null = none). */
    void setTimeline(Timeline next) {
        unsubscribe.run();
        timeline = next;
        unsubscribe = next == null ? () -> { } : next.addListener(e -> {
            syncHeaders();
            redraw();
        });
        scrollSeconds = 0;
        scrollY = 0;
        headerBox.setTranslateY(0);
        syncHeaders();
        fitPending = true;
        redraw();
    }

    void setSplitTool(boolean on) {
        splitTool = on;
        canvas.setCursor(on ? Cursor.CROSSHAIR : Cursor.DEFAULT);
    }

    boolean splitTool() { return splitTool; }

    void redraw() { dirty = true; }

    private void syncHeaders() {
        List<Track> tracks = timeline == null ? List.of() : timeline.project().tracks;
        List<String> ids = tracks.stream().map(t -> t.id).toList();
        if (!ids.equals(List.copyOf(headers.keySet()))) {
            Map<String, TrackHeader> old = new LinkedHashMap<>(headers);
            headers.clear();
            for (String id : ids) headers.put(id, old.containsKey(id) ? old.get(id) : new TrackHeader(ui, id));
            headerBox.getChildren().setAll(headers.values());
        }
        String selected = timeline == null ? null : timeline.selection().trackId();
        for (Track t : tracks) headers.get(t.id).refresh(t, t.id.equals(selected));
        empty.setVisible(timeline != null && tracks.isEmpty());
    }

    // ------------------------------------------------------------------ geometry
    private double viewWidth() { return canvas.getWidth(); }

    private double laneHeight() { return Math.max(0, canvas.getHeight() - RULER_HEIGHT); }

    /** View x of a time; the timeline starts a few pixels in, so that the playhead at zero is fully visible. */
    private double xOf(double seconds) { return (seconds - scrollSeconds) * pxPerSecond + LEAD_IN; }

    private double timeAt(double x) { return Math.max(0.0, scrollSeconds + (x - LEAD_IN) / pxPerSecond); }

    private double laneY(int index) { return RULER_HEIGHT + index * TRACK_HEIGHT - scrollY; }

    private Track trackAt(double y) {
        if (timeline == null || y < RULER_HEIGHT) return null;
        int index = (int) Math.floor((y - RULER_HEIGHT + scrollY) / TRACK_HEIGHT);
        List<Track> tracks = timeline.project().tracks;
        return index >= 0 && index < tracks.size() ? tracks.get(index) : null;
    }

    private Hit hit(double x, double y) {
        Track t = trackAt(y);
        if (t == null) return null;
        for (int i = t.clips.size() - 1; i >= 0; i--) {  // the clip drawn last is on top
            Clip c = t.clips.get(i);
            if (c.muted) continue;
            double x0 = xOf(c.start), x1 = xOf(c.end());
            if (x >= x0 && x <= Math.max(x1, x0 + 3)) return new Hit(t, c, x0, x1);
        }
        return null;
    }

    private double contentSeconds() {
        double view = viewWidth() / pxPerSecond;
        double length = timeline == null ? 0.0 : Math.max(timeline.length(), timeline.project().loop.end);
        return Math.max(view, length + view * 0.5);
    }

    private void clampScroll() {
        double view = viewWidth() / pxPerSecond;
        scrollSeconds = Math.max(0.0, Math.min(scrollSeconds, Math.max(0.0, contentSeconds() - view)));
        double contentHeight = timeline == null ? 0 : timeline.project().tracks.size() * TRACK_HEIGHT + 24;
        scrollY = Math.max(0.0, Math.min(scrollY, Math.max(0.0, contentHeight - laneHeight())));
        syncingBars = true;
        double maxX = Math.max(0.0, contentSeconds() - view);
        hbar.setMin(0);
        hbar.setMax(maxX);
        hbar.setVisibleAmount(maxX <= 0 ? 1 : maxX * view / contentSeconds());
        hbar.setValue(scrollSeconds);
        hbar.setUnitIncrement(view / 20);
        hbar.setBlockIncrement(view * 0.8);
        hbar.setDisable(maxX <= 0);
        double maxY = Math.max(0.0, contentHeight - laneHeight());
        vbar.setMin(0);
        vbar.setMax(maxY);
        vbar.setVisibleAmount(maxY <= 0 ? 1 : maxY * laneHeight() / contentHeight);
        vbar.setValue(scrollY);
        vbar.setUnitIncrement(TRACK_HEIGHT / 3);
        vbar.setBlockIncrement(TRACK_HEIGHT * 2);
        vbar.setDisable(maxY <= 0);
        headerBox.setTranslateY(-scrollY);
        syncingBars = false;
    }

    // ------------------------------------------------------------------ zoom and scroll
    double zoom() { return pxPerSecond; }

    /** Zooms by a factor around a view position (in pixels). */
    void zoomAround(double factor, double x) {
        double t = scrollSeconds + (x - LEAD_IN) / pxPerSecond;
        pxPerSecond = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, pxPerSecond * factor));
        scrollSeconds = t - (x - LEAD_IN) / pxPerSecond;
        redraw();
    }

    void zoomIn() { zoomAround(1.4, anchorX()); }

    void zoomOut() { zoomAround(1 / 1.4, anchorX()); }

    /** The playhead when it is visible, otherwise the middle of the view. */
    private double anchorX() {
        double x = xOf(ui.clock.session().position());
        return x >= 0 && x <= viewWidth() ? x : viewWidth() / 2;
    }

    /** Shows the whole project. */
    void zoomToFit() {
        if (timeline == null || viewWidth() < 50) {
            fitPending = true;
            return;
        }
        double length = Math.max(timeline.length(), timeline.project().loop.valid() ? timeline.project().loop.end : 0.0);
        if (length <= 0.0) length = timeline.grid().secondsPerBar() * 8;
        pxPerSecond = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, (viewWidth() - 40) / (length * 1.04)));
        scrollSeconds = 0;
        redraw();
    }

    private void scrollVertically(double pixels) {
        scrollY += pixels;
        redraw();
    }

    private void scrolled(ScrollEvent e) {
        if (e.isControlDown()) {
            zoomAround(e.getDeltaY() > 0 ? 1.18 : 1 / 1.18, e.getX());
        } else if (e.isShiftDown() || Math.abs(e.getDeltaX()) > Math.abs(e.getDeltaY())) {
            double delta = Math.abs(e.getDeltaX()) > Math.abs(e.getDeltaY()) ? e.getDeltaX() : e.getDeltaY();
            scrollSeconds -= delta / pxPerSecond;
            redraw();
        } else if (vbar.isDisabled()) {
            scrollSeconds -= e.getDeltaY() / pxPerSecond;
            redraw();
        } else {
            scrollVertically(-e.getDeltaY());
        }
        e.consume();
    }

    /** Keeps the playhead in view while the transport runs. */
    private void follow(double position) {
        double x = xOf(position), w = viewWidth();
        if (x > w - 24 || x < 0) {
            scrollSeconds = position - 60 / pxPerSecond;
            redraw();
        }
    }

    // ------------------------------------------------------------------ mouse
    private void pressed(MouseEvent e) {
        requestFocus();
        if (menu != null) menu.hide();
        if (timeline == null) return;
        double x = e.getX(), y = e.getY(), t = timeAt(x);
        if (e.getButton() == MouseButton.SECONDARY) {
            showMenu(e);
            return;
        }
        if (e.getButton() != MouseButton.PRIMARY) return;
        dragMoved = false;
        dragLastX = x;
        dragLastY = y;
        Project p = timeline.project();
        if (y < RULER_SPLIT) {  // loop band
            double ls = xOf(p.loop.start), le = xOf(p.loop.end);
            if (p.loop.valid() && Math.abs(x - ls) <= EDGE) {
                drag = Drag.LOOP_START;
            } else if (p.loop.valid() && Math.abs(x - le) <= EDGE) {
                drag = Drag.LOOP_END;
            } else {
                drag = Drag.LOOP_NEW;
                dragAnchor = snap(t, e);
            }
            return;
        }
        if (y < RULER_HEIGHT) {
            drag = Drag.SEEK;
            ui.studio.seek(e.isShiftDown() ? timeline.snap(t) : t);
            return;
        }
        Hit hit = hit(x, y);
        if (hit != null) {
            Clip c = hit.clip();
            if (splitTool) {
                timeline.split(c.id, snap(t, e));
                return;
            }
            if (e.isControlDown()) timeline.selectClip(c.id, true);
            else if (!timeline.selection().isSelected(c.id)) timeline.selectClip(c.id, false);
            else timeline.selectTrack(hit.track().id);
            dragClip = c.id;
            boolean wide = hit.x1() - hit.x0() > EDGE * 3;
            if (wide && x - hit.x0() <= EDGE) drag = Drag.TRIM_START;
            else if (wide && hit.x1() - x <= EDGE) drag = Drag.TRIM_END;
            else {
                drag = Drag.MOVE;
                dragGrab = t - c.start;
            }
            if (e.getClickCount() == 2 && drag == Drag.MOVE) ui.studio.seek(c.start);
            return;
        }
        // empty lane: place the playhead, select the track, and start a time selection
        timeline.clearClipSelection();
        Track track = trackAt(y);
        if (track != null) timeline.selectTrack(track.id);
        double snapped = snap(t, e);
        ui.studio.seek(snapped);
        drag = Drag.RANGE;
        dragAnchor = snapped;
    }

    private double snap(double seconds, MouseEvent e) { return e.isAltDown() ? Math.max(0.0, seconds) : timeline.snap(seconds); }

    private void dragged(MouseEvent e) {
        if (timeline == null || drag == Drag.NONE) return;
        double x = e.getX(), t = timeAt(x);
        if (!dragMoved && Math.abs(x - dragLastX) < 3 && Math.abs(e.getY() - dragLastY) < 3) return;
        dragMoved = true;
        switch (drag) {
            case SEEK -> ui.studio.seek(e.isShiftDown() ? timeline.snap(t) : t);
            case LOOP_NEW -> {
                timeline.setLoop(dragAnchor, snap(t, e));
                if (timeline.project().loop.valid()) timeline.setLoopEnabled(true);
            }
            case LOOP_START -> timeline.setLoop(Math.min(snap(t, e), timeline.project().loop.end - 0.05), timeline.project().loop.end);
            case LOOP_END -> timeline.setLoop(timeline.project().loop.start, Math.max(snap(t, e), timeline.project().loop.start + 0.05));
            case MOVE -> {
                Clip c = timeline.project().clip(dragClip).orElse(null);
                if (c == null) return;
                double wanted = snap(t - dragGrab, e);
                List<String> selected = timeline.selection().clips();
                if (selected.size() > 1 && selected.contains(dragClip)) {
                    timeline.moveClips(selected, wanted - c.start, null);
                } else {
                    Track target = trackAt(e.getY());
                    timeline.moveClip(dragClip, wanted, target == null ? null : target.id);
                }
            }
            case TRIM_START -> timeline.trimStart(dragClip, snap(t, e));
            case TRIM_END -> timeline.trimEnd(dragClip, snap(t, e));
            case RANGE -> timeline.setTimeRange(dragAnchor, snap(t, e));
            default -> { }
        }
        // dragging against the edge scrolls
        if (x > viewWidth() - 12) scrollSeconds += 14 / pxPerSecond;
        else if (x < 12) scrollSeconds -= 14 / pxPerSecond;
        redraw();
    }

    private void released(MouseEvent e) {
        if (timeline == null) return;
        if (!dragMoved) {
            if (drag == Drag.RANGE) timeline.clearTimeRange();
            else if (drag == Drag.LOOP_NEW) {  // a plain click in the loop band switches the loop on / off
                Project p = timeline.project();
                double t = timeAt(e.getX());
                if (p.loop.valid() && t >= p.loop.start && t <= p.loop.end) timeline.setLoopEnabled(!p.loop.enabled);
            }
        }
        timeline.endGesture();
        drag = Drag.NONE;
        dragClip = null;
    }

    private void moved(MouseEvent e) {
        if (timeline == null) return;
        if (splitTool) {
            canvas.setCursor(e.getY() >= RULER_HEIGHT ? Cursor.CROSSHAIR : Cursor.DEFAULT);
            return;
        }
        Cursor cursor = Cursor.DEFAULT;
        if (e.getY() < RULER_SPLIT) {
            Project p = timeline.project();
            if (p.loop.valid() && (Math.abs(e.getX() - xOf(p.loop.start)) <= EDGE || Math.abs(e.getX() - xOf(p.loop.end)) <= EDGE)) cursor = Cursor.H_RESIZE;
        } else if (e.getY() >= RULER_HEIGHT) {
            Hit hit = hit(e.getX(), e.getY());
            if (hit != null) {
                boolean wide = hit.x1() - hit.x0() > EDGE * 3;
                cursor = wide && (e.getX() - hit.x0() <= EDGE || hit.x1() - e.getX() <= EDGE) ? Cursor.H_RESIZE : Cursor.OPEN_HAND;
            }
        }
        if (canvas.getCursor() != cursor) canvas.setCursor(cursor);
    }

    private void showMenu(MouseEvent e) {
        menu = new ContextMenu();
        double t = timeline.snap(timeAt(e.getX()));
        Hit hit = e.getY() >= RULER_HEIGHT ? hit(e.getX(), e.getY()) : null;
        Track track = trackAt(e.getY());
        if (hit != null) {
            Clip c = hit.clip();
            if (!timeline.selection().isSelected(c.id)) timeline.selectClip(c.id, false);
            double position = ui.studio.position();
            MenuItem splitHere = item("Split here", () -> timeline.split(c.id, t));
            MenuItem splitPlayhead = item("Split at the playhead", () -> timeline.split(c.id, position));
            splitPlayhead.setDisable(position <= c.start || position >= c.end());
            MenuItem duplicate = item("Duplicate", () -> {
                Clip copy = timeline.duplicateClip(c.id);
                if (copy != null) timeline.selectClip(copy.id, false);
            });
            MenuItem rename = item("Rename...", () -> com.bybobylab.ui.controls.Dialogs.prompt(ui.window(), "Rename clip", "Name", c.name).ifPresent(n -> timeline.renameClip(c.id, n)));
            Menu gain = new Menu("Clip gain");
            for (double db : new double[] {6, 3, 0, -3, -6, -12}) {
                gain.getItems().add(item(String.format(Locale.ROOT, "%+.0f dB", db), () -> {
                    timeline.setClipGainDb(c.id, db);
                    timeline.endGesture();
                }));
            }
            menu.getItems().addAll(splitHere, splitPlayhead, duplicate, rename, gain);
            List<Clip> takes = timeline.takes(c.id);
            if (takes.size() > 1) {
                Menu takeMenu = new Menu("Takes");
                for (Clip take : takes) {
                    RadioMenuItem option = new RadioMenuItem("Take " + take.takeNumber + (take.name.isBlank() ? "" : "  -  " + take.name));
                    option.setSelected(!take.muted);
                    option.setOnAction(a -> timeline.setActiveTake(take.id));
                    takeMenu.getItems().add(option);
                }
                takeMenu.getItems().addAll(new SeparatorMenuItem(), item("Delete all takes", () -> timeline.deleteTakeGroup(c.id)));
                menu.getItems().add(takeMenu);
            }
            MenuItem reamp = item("Re-amp...", () -> { if (onReamp != null) onReamp.accept(c.id); });
            MenuItem di = item("DI to a new track (with insert effects)", () -> { if (onDiToTrack != null) onDiToTrack.accept(c.id); });
            reamp.setDisable(!c.hasDi());
            di.setDisable(!c.hasDi());
            if (!c.hasDi()) reamp.setText("Re-amp... (no DI was recorded for this clip)");
            menu.getItems().addAll(new SeparatorMenuItem(), reamp, di, new SeparatorMenuItem(),
                    item(timeline.selection().clips().size() > 1 ? "Delete selected clips" : "Delete", () -> timeline.deleteClips(timeline.selection().clips())));
        } else {
            if (e.getY() < RULER_HEIGHT || timeline.selection().hasRange()) {
                MenuItem loopSelection = item("Loop the time selection", () -> {
                    timeline.setLoop(timeline.selection().rangeStart(), timeline.selection().rangeEnd());
                    timeline.setLoopEnabled(true);
                });
                loopSelection.setDisable(!timeline.selection().hasRange());
                MenuItem toggle = item(timeline.project().loop.enabled ? "Switch the loop off" : "Switch the loop on", () -> timeline.setLoopEnabled(!timeline.project().loop.enabled));
                toggle.setDisable(!timeline.project().loop.valid());
                MenuItem clear = item("Clear the time selection", timeline::clearTimeRange);
                clear.setDisable(!timeline.selection().hasRange());
                menu.getItems().addAll(loopSelection, toggle, clear, new SeparatorMenuItem());
            }
            menu.getItems().add(item("Move the playhead here", () -> ui.studio.seek(t)));
            if (track != null) {
                menu.getItems().add(item("Import audio to \"" + track.name + "\" here...", () -> {
                    List<Path> files = com.bybobylab.ui.controls.Dialogs.openFiles(ui.window(), "Import audio", null, com.bybobylab.ui.controls.Dialogs.AUDIO_FILES);
                    if (!files.isEmpty()) ui.importFiles(files, track.id, t);
                }));
            }
            menu.getItems().addAll(item("Add a track", ui::addTrack), item("Select all clips", timeline::selectAllClips));
        }
        menu.show(canvas, e.getScreenX(), e.getScreenY());
    }

    private java.util.function.Consumer<String> onReamp, onDiToTrack;

    /** Callbacks for the clip actions that need panels of the workspace. */
    void setClipActions(java.util.function.Consumer<String> reamp, java.util.function.Consumer<String> diToTrack) {
        onReamp = reamp;
        onDiToTrack = diToTrack;
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem m = new MenuItem(text);
        m.setOnAction(e -> action.run());
        return m;
    }

    // ------------------------------------------------------------------ layout
    @Override
    protected void layoutChildren() {
        double w = getWidth(), h = getHeight();
        double bar = BAR, canvasW = Math.max(1, w - HEADER_WIDTH - bar), canvasH = Math.max(1, h - bar);
        corner.resizeRelocate(0, 0, HEADER_WIDTH, RULER_HEIGHT);
        headerViewport.resizeRelocate(0, RULER_HEIGHT, HEADER_WIDTH, Math.max(0, canvasH - RULER_HEIGHT));
        headerBox.resizeRelocate(0, 0, HEADER_WIDTH, Math.max(headerBox.prefHeight(HEADER_WIDTH), 1));
        canvas.relocate(HEADER_WIDTH, 0);
        overlay.relocate(HEADER_WIDTH, 0);
        if (canvas.getWidth() != canvasW || canvas.getHeight() != canvasH) {
            canvas.setWidth(canvasW);
            canvas.setHeight(canvasH);
            overlay.setWidth(canvasW);
            overlay.setHeight(canvasH);
            redraw();
        }
        hbar.resizeRelocate(HEADER_WIDTH, h - bar, canvasW, bar);
        vbar.resizeRelocate(w - bar, RULER_HEIGHT, bar, Math.max(0, canvasH - RULER_HEIGHT));
        double ew = Math.min(canvasW - 20, empty.prefWidth(-1)), eh = empty.prefHeight(-1);
        empty.resizeRelocate(HEADER_WIDTH + (canvasW - ew) / 2, RULER_HEIGHT + 60, ew, eh);
        double cw = countIn.prefWidth(-1), ch = countIn.prefHeight(-1);
        countIn.resizeRelocate(HEADER_WIDTH + (canvasW - cw) / 2, RULER_HEIGHT + Math.max(10, (canvasH - RULER_HEIGHT - ch) / 2), cw, ch);
    }

    @Override protected double computePrefHeight(double width) { return 320; }

    @Override protected double computeMinHeight(double width) { return RULER_HEIGHT + TRACK_HEIGHT; }

    @Override protected double computePrefWidth(double height) { return 800; }

    // ------------------------------------------------------------------ per frame
    private void frame() {
        SessionState s = ui.clock.session();
        double position = ui.studio.sessionOwner() ? s.position() : 0.0;
        if (fitPending && viewWidth() > 50 && timeline != null) {
            fitPending = false;
            zoomToFit();
        }
        if ((s.playing() || s.recording()) && drag == Drag.NONE) follow(position);
        if (s.recording() && recordFrom < 0) recordFrom = position;
        if (!s.recording() && s.recordState() == 0 && ui.studio.recordState() == Studio.RecordState.IDLE) recordFrom = -1;
        if (dirty) {
            dirty = false;
            clampScroll();
            draw();
            overlayDirty = true;
        }
        if (overlayDirty || position != lastPosition || s.recordState() != lastRecordState) {
            overlayDirty = false;
            lastPosition = position;
            lastRecordState = s.recordState();
            drawOverlay(position, s);
        }
        if (timeline != null) {
            int i = 0;
            for (Track t : timeline.project().tracks) {
                TrackHeader header = headers.get(t.id);
                if (header != null) header.updateMeter(ui.clock, i);
                i++;
            }
            if (s.countingIn()) {
                double beat = timeline.grid().secondsPerBeat();
                countIn.setText(Integer.toString((int) Math.max(1, Math.ceil(s.countInRemaining() / beat - 1.0e-6))));
                if (!countIn.isVisible()) {
                    countIn.setVisible(true);
                    requestLayout();
                }
            } else if (countIn.isVisible()) {
                countIn.setVisible(false);
            }
        }
    }

    // ------------------------------------------------------------------ drawing
    private void draw() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = canvas.getWidth(), h = canvas.getHeight();
        g.setFill(Theme.BG0);
        g.fillRect(0, 0, w, h);
        if (timeline == null) {
            drawRulerBackground(g, w);
            return;
        }
        Project p = timeline.project();
        TimeGrid grid = timeline.grid();
        String selectedTrack = timeline.selection().trackId();
        // lanes
        for (int i = 0; i < p.tracks.size(); i++) {
            double y = laneY(i);
            if (y > h || y + TRACK_HEIGHT < RULER_HEIGHT) continue;
            Track t = p.tracks.get(i);
            g.setFill(t.id.equals(selectedTrack) ? LANE_SELECTED : (i % 2 == 0 ? LANE_A : LANE_B));
            g.fillRect(0, y, w, TRACK_HEIGHT);
            g.setFill(Theme.LINE_SOFT);
            g.fillRect(0, y + TRACK_HEIGHT - 1, w, 1);
        }
        drawGrid(g, grid, w, h);
        // loop region and time selection across the lanes
        if (p.loop.valid()) {
            double x0 = xOf(p.loop.start), x1 = xOf(p.loop.end);
            g.setFill(Theme.ACCENT.deriveColor(0, 1, 1, p.loop.enabled ? 0.055 : 0.02));
            g.fillRect(x0, RULER_HEIGHT, x1 - x0, h - RULER_HEIGHT);
            g.setFill(Theme.ACCENT.deriveColor(0, 1, 1, p.loop.enabled ? 0.45 : 0.15));
            g.fillRect(Math.round(x0), RULER_HEIGHT, 1, h - RULER_HEIGHT);
            g.fillRect(Math.round(x1), RULER_HEIGHT, 1, h - RULER_HEIGHT);
        }
        // clips
        for (int i = 0; i < p.tracks.size(); i++) {
            double y = laneY(i);
            if (y > h || y + TRACK_HEIGHT < RULER_HEIGHT) continue;
            Track t = p.tracks.get(i);
            Color base = StudioUi.color(t);
            for (Clip c : t.clips) if (!c.muted) drawClip(g, p, t, c, base, y, w);
        }
        if (timeline.selection().hasRange()) {
            double x0 = xOf(timeline.selection().rangeStart()), x1 = xOf(timeline.selection().rangeEnd());
            g.setFill(Theme.CYAN.deriveColor(0, 1, 1, 0.10));
            g.fillRect(x0, RULER_HEIGHT, x1 - x0, h - RULER_HEIGHT);
            g.setFill(Theme.CYAN.deriveColor(0, 1, 1, 0.7));
            g.fillRect(Math.round(x0), RULER_HEIGHT, 1, h - RULER_HEIGHT);
            g.fillRect(Math.round(x1), RULER_HEIGHT, 1, h - RULER_HEIGHT);
        }
        drawRuler(g, p, grid, w);
    }

    private void drawGrid(GraphicsContext g, TimeGrid grid, double w, double h) {
        double beat = grid.secondsPerBeat(), beatPx = beat * pxPerSecond, barPx = beatPx * grid.beatsPerBar();
        int barStep = 1;
        while (barPx * barStep < 14) barStep *= 2;
        long first = (long) Math.floor(scrollSeconds / beat);
        long last = (long) Math.ceil((scrollSeconds + w / pxPerSecond) / beat);
        for (long b = first; b <= last; b++) {
            boolean isBar = b % grid.beatsPerBar() == 0;
            if (!isBar && beatPx < 9) continue;
            if (isBar && (b / grid.beatsPerBar()) % barStep != 0) continue;
            double x = Math.round(xOf(b * beat));
            g.setFill(isBar ? GRID_BAR : GRID_BEAT);
            g.fillRect(x, RULER_HEIGHT, 1, h - RULER_HEIGHT);
        }
    }

    private void drawClip(GraphicsContext g, Project p, Track t, Clip c, Color base, double laneY, double w) {
        double x0 = xOf(c.start), x1 = xOf(c.end());
        if (x1 < 0 || x0 > w) return;
        boolean selected = timeline.selection().isSelected(c.id);
        double y = laneY + 3, height = TRACK_HEIGHT - 7, title = 15;
        double left = Math.max(x0, -4), right = Math.min(x1, w + 4), width = Math.max(1.5, right - left);
        g.setFill(Theme.BG1.interpolate(base, selected ? 0.36 : 0.22));
        g.fillRoundRect(left, y, width, height, 5, 5);
        g.setFill(Theme.BG1.interpolate(base, selected ? 0.78 : 0.55));
        g.fillRoundRect(left, y, width, title, 5, 5);
        g.fillRect(left, y + 6, width, title - 6);

        // waveform
        double top = y + title + 1, bottom = y + height - 1, mid = (top + bottom) / 2, half = (bottom - top) / 2;
        Path file = p.resolve(c.file);
        Waveform wave = file == null ? null : ui.waveforms.get(file);
        g.setFill(base.deriveColor(0, 1, 1, 0.22));
        g.fillRect(left, Math.round(mid), width, 1);
        if (wave != null) {
            double gain = SessionBuilder.linear(c.gainDb), secondsPerPixel = 1.0 / pxPerSecond;
            g.setFill(base.interpolate(Color.WHITE, selected ? 0.42 : 0.2));
            int from = (int) Math.max(0, Math.floor(x0)), to = (int) Math.min(w, Math.ceil(x1));
            for (int px = from; px < to; px++) {
                double t0 = c.offset + (px - x0) * secondsPerPixel;
                if (t0 < c.offset - secondsPerPixel) continue;
                if (!wave.range(Math.max(t0, 0), t0 + secondsPerPixel, minMax)) continue;
                double hi = Math.max(-1.0, Math.min(1.0, minMax[1] * gain)), lo = Math.max(-1.0, Math.min(1.0, minMax[0] * gain));
                double yTop = mid - hi * half, yBottom = mid - lo * half;
                g.fillRect(px, yTop, 1, Math.max(1.0, yBottom - yTop));
            }
        } else if (width > 70) {
            boolean offline = file == null || ui.waveforms.unreadable(file);
            g.setFill(offline ? Theme.DANGER : Theme.TEXT_FAINT);
            g.setFont(SMALL);
            g.setTextAlign(TextAlignment.LEFT);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(offline ? "Media offline: " + c.file : "Reading waveform...", Math.max(left, 0) + 8, mid + 14, width - 12);
        }
        // fades
        double fadeIn = c.fadeIn * pxPerSecond, fadeOut = c.fadeOut * pxPerSecond;
        if (fadeIn > 2) {
            g.setFill(Color.color(0, 0, 0, 0.42));
            g.fillPolygon(new double[] {x0, x0 + fadeIn, x0}, new double[] {top, top, bottom}, 3);
            g.setStroke(Theme.TEXT.deriveColor(0, 1, 1, 0.75));
            g.setLineWidth(1);
            g.strokeLine(x0, bottom, x0 + fadeIn, top);
        }
        if (fadeOut > 2) {
            g.setFill(Color.color(0, 0, 0, 0.42));
            g.fillPolygon(new double[] {x1, x1 - fadeOut, x1}, new double[] {top, top, bottom}, 3);
            g.setStroke(Theme.TEXT.deriveColor(0, 1, 1, 0.75));
            g.setLineWidth(1);
            g.strokeLine(x1 - fadeOut, top, x1, bottom);
        }
        // border
        g.setStroke(selected ? Theme.TEXT : base.deriveColor(0, 1, 1, 0.85));
        g.setLineWidth(selected ? 1.5 : 1);
        g.strokeRoundRect(left + 0.5, y + 0.5, width - 1, height - 1, 5, 5);
        // title and badges
        if (width > 26) {
            g.save();
            g.beginPath();
            g.rect(Math.max(left, 0), y, Math.min(width, w), title);
            g.clip();
            double textX = Math.max(left, 0) + 6, badgeRight = right - 5;
            g.setTextBaseline(VPos.CENTER);
            if (c.inTakeGroup() && width > 110) {
                String badge = "TAKE " + c.takeNumber + "/" + t.takeGroup(c.takeGroup).size();
                badgeRight = badge(g, badge, badgeRight, y + title / 2);
            }
            if (c.hasDi() && width > 150) badgeRight = badge(g, "DI", badgeRight, y + title / 2);
            if (Clip.SOURCE_REAMP.equals(c.source) && width > 190) badgeRight = badge(g, "RE-AMP", badgeRight, y + title / 2);
            g.setFont(SMALL);
            g.setTextAlign(TextAlignment.LEFT);
            g.setFill(Color.web("#f6fafe"));
            String name = c.name.isBlank() ? c.file.substring(Math.max(c.file.lastIndexOf('/'), c.file.lastIndexOf('\\')) + 1) : c.name;
            g.fillText(name, textX, y + title / 2 + 0.5, Math.max(10, badgeRight - textX - 6));
            g.restore();
        }
    }

    /** Draws a small tag ending at {@code right}; returns the x where the next one may end. */
    private static double badge(GraphicsContext g, String text, double right, double centerY) {
        double width = text.length() * 5.6 + 8;
        g.setFill(Color.color(0, 0, 0, 0.38));
        g.fillRoundRect(right - width, centerY - 5.5, width, 11, 4, 4);
        g.setFont(TINY);
        g.setTextAlign(TextAlignment.CENTER);
        g.setFill(Color.web("#eaf2fa"));
        g.fillText(text, right - width / 2, centerY + 0.5);
        return right - width - 4;
    }

    private void drawRulerBackground(GraphicsContext g, double w) {
        g.setFill(RULER_TOP);
        g.fillRect(0, 0, w, RULER_SPLIT);
        g.setFill(RULER_BOTTOM);
        g.fillRect(0, RULER_SPLIT, w, RULER_HEIGHT - RULER_SPLIT);
        g.setFill(Color.BLACK);
        g.fillRect(0, RULER_HEIGHT - 1, w, 1);
        g.setFill(Theme.LINE_SOFT);
        g.fillRect(0, RULER_SPLIT, w, 1);
    }

    private void drawRuler(GraphicsContext g, Project p, TimeGrid grid, double w) {
        drawRulerBackground(g, w);
        // loop band
        if (p.loop.valid()) {
            double x0 = xOf(p.loop.start), x1 = xOf(p.loop.end);
            g.setFill(Theme.ACCENT.deriveColor(0, 1, 1, p.loop.enabled ? 0.42 : 0.13));
            g.fillRect(x0, 2, x1 - x0, RULER_SPLIT - 4);
            g.setFill(p.loop.enabled ? Theme.ACCENT : Theme.ACCENT.deriveColor(0, 0.7, 0.7, 1));
            g.fillRect(x0, 2, 2, RULER_SPLIT - 4);
            g.fillRect(x1 - 2, 2, 2, RULER_SPLIT - 4);
            g.fillRect(x0, 2, x1 - x0, 1.5);
        }
        // bars and beats
        double beat = grid.secondsPerBeat(), beatPx = beat * pxPerSecond, barPx = beatPx * grid.beatsPerBar();
        int labelStep = 1;
        while (barPx * labelStep < 46) labelStep *= 2;
        g.setFont(MONO);
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.CENTER);
        long firstBeat = (long) Math.floor(scrollSeconds / beat), lastBeat = (long) Math.ceil((scrollSeconds + w / pxPerSecond) / beat);
        for (long b = firstBeat; b <= lastBeat; b++) {
            double x = Math.round(xOf(b * beat));
            boolean isBar = b % grid.beatsPerBar() == 0;
            long bar = b / grid.beatsPerBar();
            if (isBar) {
                boolean labelled = bar % labelStep == 0;
                if (!labelled && barPx < 6) continue;
                g.setFill(labelled ? Theme.TEXT_DIM : Theme.TEXT_FAINT);
                g.fillRect(x, labelled ? 4 : 13, 1, labelled ? RULER_SPLIT - 4 : RULER_SPLIT - 13);
                if (labelled) {
                    g.setFill(Theme.TEXT);
                    g.fillText(Long.toString(bar + 1), x + 4, 9.5);
                }
            } else if (beatPx >= 9) {
                g.setFill(Theme.TEXT_FAINT);
                g.fillRect(x, 15, 1, RULER_SPLIT - 15);
                if (beatPx >= 46) {
                    g.setFill(Theme.TEXT_FAINT);
                    g.fillText((bar + 1) + "." + (b % grid.beatsPerBar() + 1), x + 4, 9.5);
                }
            }
        }
        // time
        double[] steps = {0.1, 0.25, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600};
        double step = steps[steps.length - 1];
        for (double s : steps) {
            if (s * pxPerSecond >= 64) {
                step = s;
                break;
            }
        }
        long firstTick = (long) Math.floor(scrollSeconds / step), lastTick = (long) Math.ceil((scrollSeconds + w / pxPerSecond) / step);
        for (long k = firstTick; k <= lastTick; k++) {
            double seconds = k * step, x = Math.round(xOf(seconds));
            g.setFill(Theme.TEXT_FAINT);
            g.fillRect(x, RULER_SPLIT + 1, 1, RULER_HEIGHT - RULER_SPLIT - 2);
            g.setFill(Theme.TEXT_DIM);
            g.fillText(step < 1 ? Fx.timeMillis(seconds).replaceAll("0$", "") : Fx.time(seconds), x + 4, RULER_SPLIT + 9.5);
            for (int minor = 1; minor < 4; minor++) {  // quarter ticks
                double mx = Math.round(xOf(seconds + step * minor / 4.0));
                g.setFill(Theme.LINE);
                g.fillRect(mx, RULER_HEIGHT - 6, 1, 5);
            }
        }
    }

    private void drawOverlay(double position, SessionState s) {
        GraphicsContext g = overlay.getGraphicsContext2D();
        double w = overlay.getWidth(), h = overlay.getHeight();
        g.clearRect(0, 0, w, h);
        if (timeline == null) return;
        boolean recording = s.recording() || ui.studio.recordState() == Studio.RecordState.RECORDING;
        if (recording && recordFrom >= 0 && s.recording()) {  // the take being recorded grows on the armed track
            Project p = timeline.project();
            int index = p.armedTrack().map(t -> p.indexOf(t.id)).orElse(-1);
            if (index >= 0) {
                double y = Math.max(RULER_HEIGHT, laneY(index) + 3), x0 = xOf(Math.min(recordFrom, position)), x1 = xOf(position);
                g.setFill(Theme.DANGER.deriveColor(0, 1, 1, 0.28));
                g.fillRoundRect(x0, y, Math.max(2, x1 - x0), Math.max(0, laneY(index) + TRACK_HEIGHT - 4 - y), 5, 5);
                g.setStroke(Theme.DANGER);
                g.setLineWidth(1);
                g.strokeRoundRect(x0 + 0.5, y + 0.5, Math.max(2, x1 - x0), Math.max(0, laneY(index) + TRACK_HEIGHT - 5 - y), 5, 5);
            }
        }
        double x = Math.round(xOf(position)) + 0.5;
        if (x < -8 || x > w + 8) return;
        Color colour = recording ? Theme.DANGER : Theme.TEXT;
        g.setStroke(colour.deriveColor(0, 1, 1, 0.25));
        g.setLineWidth(3);
        g.strokeLine(x, RULER_HEIGHT, x, h);
        g.setStroke(colour);
        g.setLineWidth(1);
        g.strokeLine(x, RULER_SPLIT, x, h);
        g.setFill(colour);
        g.fillPolygon(new double[] {x - 5.5, x + 5.5, x + 5.5, x, x - 5.5}, new double[] {RULER_SPLIT + 1, RULER_SPLIT + 1, RULER_SPLIT + 8, RULER_SPLIT + 14, RULER_SPLIT + 8}, 5);
    }
}
