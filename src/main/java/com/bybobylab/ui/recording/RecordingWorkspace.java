package com.bybobylab.ui.recording;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioTypes.SessionState;
import com.bybobylab.guitar.RigLibrary;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.Studio;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.timeline.SnapMode;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.List;
import java.util.Locale;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * RECORDING: the multitrack studio. A toolbar (project, edit, grid, loop / punch / metronome, zoom, views,
 * export), the timeline, the mixer, a status line, and - in the right inspector - the properties of the
 * selected clip, track or project. The bottom transport bar drives the session through
 * {@link SessionTransport}.
 *
 * <p>The engine has one session player, shared with the PRACTICE workspace: this workspace claims it (and
 * loads the project's session again) every time it is shown and releases it when hidden.
 */
public final class RecordingWorkspace implements Workspace {
    private final AppContext context;
    private final StudioUi ui;
    private final Studio studio;
    private SessionTransport transport;
    private StackPane root;
    private InspectorPane inspector;
    private TimelineView timelineView;
    private MixerView mixerView;
    private ExportPanel exportPanel;
    private ReampPanel reampPanel;
    private final StackPane overlay = new StackPane();
    private final StackPane center = new StackPane();
    private final SplitPane split = new SplitPane();
    private VBox emptyState;
    private Timeline timeline;
    private Runnable unsubscribe = () -> { };
    private boolean updating, showing, shortcutsRegistered;
    private String view = "both";

    // toolbar
    private final Label projectName = new Label(), dirtyMark = new Label("●");
    private static final String ICON_UNDO = "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z";
    private static final String ICON_REDO = "M18.4 10.6C16.55 8.99 14.15 8 11.5 8c-4.65 0-8.58 3.03-9.96 7.22L3.9 16c1.05-3.19 4.05-5.5 7.6-5.5 1.95 0 3.73.72 5.12 1.88L13 16h9V7l-3.6 3.6z";
    private final Button save = Controls.iconButton(Icons.SAVE, "Save the project (Ctrl+S)"), undo = Controls.iconButton(ICON_UNDO, "Undo (Ctrl+Z)"),
            redo = Controls.iconButton(ICON_REDO, "Redo (Ctrl+Y)");
    private final ToggleButton splitTool = Controls.iconToggle(Icons.SCISSORS, "Split tool: click a clip to cut it (T). S cuts the selected clips at the playhead.");
    private final ToggleButton loop = Controls.iconToggle(Icons.LOOP, "Loop the loop region (L). Drag in the upper ruler to set it. Recording with the loop on makes every pass a take."),
            punch = Controls.ledToggle("PUNCH"), metronome = Controls.iconToggle(Icons.METRONOME, "Metronome while recording"), di = Controls.ledToggle("DI"),
            monitor = Controls.ledToggle("MON");
    private final Spinner<Double> tempo = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(30, 300, 120, 1));
    private final Spinner<Integer> beats = new Spinner<>(new SpinnerValueFactory.IntegerSpinnerValueFactory(1, 12, 4));
    private final Spinner<Integer> countIn = new Spinner<>(new SpinnerValueFactory.IntegerSpinnerValueFactory(0, 4, 1));
    private final ComboBox<SnapMode> snap = new ComboBox<>();
    private final Label bars = new Label("1.1.00"), time = new Label("0:00.000");
    private final ToggleButton viewTimeline = new ToggleButton("Timeline"), viewMixer = new ToggleButton("Mixer"), viewBoth = new ToggleButton("Both");
    // status line
    private final Label statusLeft = new Label(), statusRight = new Label();
    private final ProgressBar busy = new ProgressBar();

    public RecordingWorkspace(AppContext context) {
        this.context = context;
        this.ui = new StudioUi(context);
        this.studio = ui.studio;
        studio.setModelExecutor(Fx::run);
        studio.setSessionOwner(false);  // claimed when the workspace is shown
        studio.recorder().setToneNameSupplier(() -> context.find(RigLibrary.class).map(RigLibrary::currentRigName).orElse(""));
        transport = new SessionTransport(studio, ui.clock, ui::toggleRecord);

        context.events().subscribe(Studio.TimelineReplaced.class, Fx.onFx(e -> bind(e.timeline())));
        context.events().subscribe(Studio.SessionWarning.class, e -> ui.shell().toast("Some audio could not be loaded: " + e.message(), Shell.ToastKind.WARNING));
        context.events().subscribe(Studio.RecordingFailed.class, Fx.onFx(e -> Dialogs.error(ui.window(), "Recording problem", e.message())));
        context.events().subscribe(Studio.Recorded.class, e -> {
            if (e.clips().isEmpty()) {
                ui.shell().toast("Nothing was recorded - the take was too short.", Shell.ToastKind.WARNING);
            } else {
                String what = e.clips().size() > 1 ? e.clips().size() + " takes (one per loop pass)" : "Take " + e.plan().takeNumber();
                ui.shell().toast(what + " recorded on " + e.plan().trackName() + (e.plan().diPath() != null ? " - processed signal and DI" : ""), Shell.ToastKind.SUCCESS);
                if (e.result().droppedFrames() > 0) {
                    ui.shell().toast("The disk could not keep up: " + e.result().droppedFrames() + " samples were dropped in this take.", Shell.ToastKind.WARNING);
                }
            }
        });
        context.events().subscribe(Studio.RecordStateChanged.class, Fx.onFx(e -> updateToolbar()));
        context.events().subscribe(ProjectService.Saved.class, Fx.onFx(e -> updateToolbar()));
        context.settings().addListener((key, value) -> {
            if (key.startsWith("recording.") || SettingKeys.AUDIO_MONITORING.equals(key)) Fx.run(this::updateSettingsToggles);
        });
        registerShortcuts();
        if (!AppContext.demoMode()) Platform.runLater(ui::restoreLastProject);
    }

    @Override public String id() { return "recording"; }

    @Override public String title() { return "RECORDING"; }

    @Override public String iconPath() { return Icons.MICROPHONE; }

    @Override public int order() { return 300; }

    @Override public TransportController transport() { return transport; }

    @Override
    public Node inspector() {
        content();
        return inspector;
    }

    @Override
    public void onShown() {
        showing = true;
        studio.setSessionOwner(true);  // (re)loads the project's session: another workspace may have used the session player
        updateToolbar();
        if (timelineView != null) timelineView.redraw();
    }

    @Override
    public void onHidden() {
        showing = false;
        if (studio.recordState() == Studio.RecordState.RECORDING) studio.stopRecording();  // the take is kept and placed
        else if (studio.state().playing()) studio.pause();
        studio.setSessionOwner(false);
    }

    @Override public List<String> screenshotStates() { return List.of("timeline", "mixer", "export", "reamp"); }

    @Override
    public void showScreenshotState(String state) {
        content();
        hideOverlay();
        Timeline tl = timeline;
        Clip take = null;
        if (tl != null) {
            for (Track t : tl.project().tracks) for (Clip c : t.clips) if (take == null && !c.muted && c.inTakeGroup()) take = c;
        }
        switch (state) {
            case "timeline" -> {
                setView("timeline");
                if (take != null) tl.selectClip(take.id, false);
                if (tl != null) tl.setTimeRange(2.0, 4.0);
            }
            case "mixer" -> {
                setView("mixer");
                if (tl != null) {
                    tl.clearClipSelection();
                    tl.clearTimeRange();
                    if (!tl.project().tracks.isEmpty()) tl.selectTrack(tl.project().tracks.get(tl.project().tracks.size() - 1).id);
                }
            }
            case "export" -> {
                setView("both");
                showExport();
            }
            case "reamp" -> {
                setView("both");
                if (take != null) {
                    tl.selectClip(take.id, false);
                    showReamp(take.id);
                }
            }
            default -> setView("both");
        }
    }

    // ------------------------------------------------------------------ construction
    @Override
    public Node content() {
        if (root != null) return root;
        timelineView = new TimelineView(ui);
        mixerView = new MixerView(ui);
        inspector = new InspectorPane(ui, this::showReamp, this::diToNewTrack);
        exportPanel = new ExportPanel(ui, this::hideOverlay);
        reampPanel = new ReampPanel(ui, this::hideOverlay);
        timelineView.setClipActions(this::showReamp, this::diToNewTrack);

        split.setOrientation(Orientation.VERTICAL);
        split.getStyleClass().add("rec-split");
        emptyState = buildEmptyState();
        VBox main = new VBox(buildToolbar(), buildTransportRow(), center, buildStatusLine());
        VBox.setVgrow(center, Priority.ALWAYS);
        main.getStyleClass().add("rec-main");

        overlay.getStyleClass().add("rec-overlay");
        overlay.setVisible(false);
        overlay.setOnMouseClicked(e -> {
            if (e.getTarget() == overlay && !exportPanel.running() && !reampPanel.running()) hideOverlay();
        });
        root = new StackPane(main, overlay);
        root.getStyleClass().add("rec-workspace");

        view = context.settings().getString(StudioUi.VIEW_KEY, "both");
        ui.clock.whileShowing(root, this::frame);
        bind(studio.timeline());
        updateSettingsToggles();
        return root;
    }

    private Node buildToolbar() {
        projectName.getStyleClass().add("rec-project-name");
        dirtyMark.getStyleClass().add("rec-dirty");
        dirtyMark.setTooltip(new Tooltip("Unsaved changes. They are autosaved every minute and before every take."));
        save.setOnAction(e -> ui.saveProject());
        Button saveAs = Controls.iconButton(Icons.COPY, "Save as... (continue in a copy of the project)");
        saveAs.setOnAction(e -> ui.saveProjectAs());
        undo.setOnAction(e -> { if (timeline != null) timeline.undo(); });
        redo.setOnAction(e -> { if (timeline != null) timeline.redo(); });
        Button addTrack = Controls.button("Track", Icons.PLUS);
        addTrack.setTooltip(new Tooltip("Add an audio track (Ctrl+T)"));
        addTrack.setOnAction(e -> ui.addTrack());

        MenuButton importMenu = new MenuButton("Import");
        importMenu.setGraphic(Icons.of(Icons.IMPORT, 14));
        importMenu.setTooltip(new Tooltip("Import audio files. You can also drop files from Explorer onto the timeline."));
        MenuItem importFiles = new MenuItem("Import audio files...");
        importFiles.setOnAction(e -> ui.chooseAndImport());
        CheckMenuItem copy = new CheckMenuItem("Copy imported files into the project folder (recommended)");
        copy.setSelected(context.settings().getBoolean(StudioUi.IMPORT_COPY_KEY, true));
        copy.setOnAction(e -> context.settings().put(StudioUi.IMPORT_COPY_KEY, copy.isSelected()));
        importMenu.getItems().addAll(importFiles, copy);

        splitTool.setOnAction(e -> timelineView.setSplitTool(splitTool.isSelected()));

        ToggleGroup views = new ToggleGroup();
        for (ToggleButton b : new ToggleButton[] {viewTimeline, viewMixer, viewBoth}) {
            b.setToggleGroup(views);
            b.getStyleClass().add("rec-view-toggle");
            b.setFocusTraversable(false);
        }
        viewTimeline.setOnAction(e -> setView("timeline"));
        viewMixer.setOnAction(e -> setView("mixer"));
        viewBoth.setOnAction(e -> setView("both"));
        HBox viewBox = new HBox(viewTimeline, viewMixer, viewBoth);
        viewBox.getStyleClass().add("rec-segmented");

        Button export = Controls.primaryButton("Export", Icons.EXPORT);
        export.setTooltip(new Tooltip("Mix down to WAV / MP3 (Ctrl+E)"));
        export.setOnAction(e -> showExport());
        Button projects = Controls.iconButton(Icons.PROJECTS, "Open the project browser");
        projects.setOnAction(e -> ui.shell().show("projects"));

        Button zoomOut = new Button("−"), zoomIn = new Button("+"), fit = new Button("Fit");
        for (Button b : new Button[] {zoomOut, zoomIn, fit}) {
            b.getStyleClass().add("rec-small-button");
            b.setFocusTraversable(false);
        }
        zoomOut.setTooltip(new Tooltip("Zoom out (Ctrl+-, or Ctrl+wheel over the timeline)"));
        zoomIn.setTooltip(new Tooltip("Zoom in (Ctrl+=, or Ctrl+wheel over the timeline)"));
        fit.setTooltip(new Tooltip("Show the whole project (Ctrl+0)"));
        zoomOut.setOnAction(e -> timelineView.zoomOut());
        zoomIn.setOnAction(e -> timelineView.zoomIn());
        fit.setOnAction(e -> timelineView.zoomToFit());
        projectName.setMinWidth(40);
        for (Node n : new Node[] {projects, save, saveAs, undo, redo, addTrack, importMenu, splitTool, zoomOut, zoomIn, fit, viewBox, export}) {
            ((javafx.scene.layout.Region) n).setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        }

        HBox bar = new HBox(6, projects, projectName, dirtyMark, save, saveAs, sep(), undo, redo, sep(), addTrack, importMenu, splitTool,
                Controls.spacer(), tag("ZOOM"), zoomOut, zoomIn, fit, sep(), viewBox, export);
        bar.getStyleClass().add("rec-toolbar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private Node buildTransportRow() {
        bars.getStyleClass().add("rec-position");
        time.getStyleClass().add("rec-position-time");
        VBox position = new VBox(bars, time);
        position.getStyleClass().addAll("time-display", "rec-position-box");
        Tooltip.install(position, new Tooltip("Playhead: bar.beat.hundredths and time"));

        tempo.setEditable(true);
        tempo.setPrefWidth(80);
        tempo.valueProperty().addListener((o, a, v) -> { if (!updating && timeline != null && v != null) timeline.setTempo(v); });
        commitOnFocusLost(tempo);
        beats.setPrefWidth(58);
        beats.valueProperty().addListener((o, a, v) -> { if (!updating && timeline != null && v != null) timeline.setBeatsPerBar(v); });
        countIn.setPrefWidth(58);
        countIn.valueProperty().addListener((o, a, v) -> { if (!updating && v != null) context.settings().put(SettingKeys.RECORDING_COUNT_IN_BARS, v); });
        countIn.setTooltip(new Tooltip("Bars of metronome count-in before a recording starts"));
        snap.getItems().setAll(SnapMode.values());
        snap.setPrefWidth(112);
        snap.setFocusTraversable(false);
        snap.setTooltip(new Tooltip("Snap edits to the grid. Hold Alt while dragging to ignore it."));
        snap.valueProperty().addListener((o, a, v) -> { if (!updating && timeline != null && v != null) timeline.setSnapMode(v); });

        loop.setOnAction(e -> toggleLoop(loop.isSelected()));
        punch.setTooltip(new Tooltip("Punch in / out: with this on, a recording captures only the selected time range (drag in an empty part of a lane to select it)."));
        punch.setOnAction(e -> {
            studio.setPunchEnabled(punch.isSelected());
            if (punch.isSelected() && timeline != null && !timeline.selection().hasRange()) {
                ui.shell().toast("Punch is on: drag across an empty part of a lane to select the range to record.", Shell.ToastKind.INFO);
            }
            updateStatus();
        });
        metronome.setOnAction(e -> context.settings().put(SettingKeys.RECORDING_METRONOME, metronome.isSelected()));
        di.setTooltip(new Tooltip("Record DI: keep the dry input signal of every take as a second file, so the take can be re-amped with another tone later."));
        di.setOnAction(e -> context.settings().put(SettingKeys.RECORDING_RECORD_DI, di.isSelected()));
        monitor.setTooltip(new Tooltip("Input monitoring: hear the processed input through the output. Recording works with monitoring off as well."));
        monitor.setOnAction(e -> ui.devices.setMonitoring(monitor.isSelected()));

        // groups stay together; the row wraps to a second line when the window is narrow
        javafx.scene.layout.FlowPane row = new javafx.scene.layout.FlowPane(12, 5, position, group(tag("TEMPO"), tempo, tag("BEATS / BAR"), beats), group(tag("SNAP"), snap),
                group(loop, punch), group(metronome, tag("COUNT-IN"), countIn, tag("BARS")), group(di, monitor));
        row.getStyleClass().addAll("rec-toolbar", "rec-toolbar-second");
        row.setAlignment(Pos.CENTER_LEFT);
        row.setRowValignment(javafx.geometry.VPos.CENTER);
        return row;
    }

    private Node buildStatusLine() {
        statusLeft.getStyleClass().add("rec-status-text");
        statusRight.getStyleClass().add("rec-status-text");
        busy.setPrefWidth(140);
        busy.setMaxHeight(8);
        Fx.setShown(busy, false);
        ui.busyProgress.addListener((o, a, v) -> {
            Fx.setShown(busy, v.doubleValue() != -1);
            busy.setProgress(v.doubleValue() < 0 ? ProgressBar.INDETERMINATE_PROGRESS : v.doubleValue());
            updateStatus();
        });
        ui.busyText.addListener((o, a, v) -> updateStatus());
        ui.clock.statusProperty().addListener((o, a, s) -> updateStatus());
        HBox line = new HBox(10, statusLeft, Controls.spacer(), statusRight, busy);
        line.getStyleClass().add("rec-status");
        line.setAlignment(Pos.CENTER_LEFT);
        return line;
    }

    private VBox buildEmptyState() {
        Label title = Controls.title("No project open");
        Label text = Controls.caption("A project holds your tracks, takes and mix. Create one to start recording, or open an existing project.");
        text.setMaxWidth(420);
        text.setAlignment(Pos.CENTER);
        Button create = Controls.primaryButton("New project", Icons.PLUS);
        create.setOnAction(e -> ui.newProject());
        Button browse = Controls.button("Browse projects", Icons.PROJECTS);
        browse.setOnAction(e -> ui.shell().show("projects"));
        HBox buttons = new HBox(10, create, browse);
        buttons.setAlignment(Pos.CENTER);
        VBox box = new VBox(12, Icons.of(Icons.MICROPHONE, 42), title, text, buttons);
        box.setAlignment(Pos.CENTER);
        box.getStyleClass().add("rec-empty");
        return box;
    }

    private static Separator sep() {
        Separator s = new Separator(Orientation.VERTICAL);
        s.getStyleClass().add("rec-sep");
        return s;
    }

    private static Label tag(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("status-label");
        l.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        return l;
    }

    private static HBox group(Node... nodes) {
        HBox box = new HBox(6, nodes);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("rec-tool-group");
        for (Node n : nodes) if (n instanceof javafx.scene.layout.Region r) r.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        return box;
    }

    private static <T> void commitOnFocusLost(Spinner<T> spinner) {
        spinner.focusedProperty().addListener((o, was, is) -> {
            if (!is) {
                try {
                    spinner.increment(0);  // parses and commits the typed text
                } catch (RuntimeException e) {
                    spinner.getEditor().setText(String.valueOf(spinner.getValue()));
                }
            }
        });
    }

    // ------------------------------------------------------------------ binding to the project
    private void bind(Timeline next) {
        if (root == null) {
            timeline = next;
            return;
        }
        unsubscribe.run();
        timeline = next;
        unsubscribe = next == null ? () -> { } : next.addListener(e -> {
            updateToolbar();
            updateStatus();
        });
        timelineView.setTimeline(next);
        mixerView.setTimeline(next);
        inspector.setTimeline(next);
        hideOverlay();
        setView(view);
        updateToolbar();
        updateStatus();
    }

    private void setView(String which) {
        view = List.of("timeline", "mixer", "both").contains(which) ? which : "both";
        context.settings().put(StudioUi.VIEW_KEY, view);
        viewTimeline.setSelected(view.equals("timeline"));
        viewMixer.setSelected(view.equals("mixer"));
        viewBoth.setSelected(view.equals("both"));
        split.getItems().clear();
        center.getChildren().clear();
        if (timeline == null) {
            center.getChildren().setAll(emptyState);
            return;
        }
        switch (view) {
            case "timeline" -> center.getChildren().setAll(timelineView);
            case "mixer" -> center.getChildren().setAll(mixerView);
            default -> {
                split.getItems().setAll(timelineView, mixerView);
                split.setDividerPositions(0.57);
                center.getChildren().setAll(split);
            }
        }
        timelineView.redraw();
    }

    private void updateToolbar() {
        if (root == null) return;
        updating = true;
        try {
            Timeline tl = timeline;
            boolean has = tl != null, idle = studio.recordState() == Studio.RecordState.IDLE;
            projectName.setText(has ? tl.project().name : "No project");
            Fx.setShown(dirtyMark, has && tl.project().dirty());
            save.setDisable(!has || !tl.project().dirty());
            undo.setDisable(!has || !tl.canUndo() || !idle);
            redo.setDisable(!has || !tl.canRedo() || !idle);
            undo.getTooltip().setText(has && tl.canUndo() ? "Undo: " + tl.undoLabel() + " (Ctrl+Z)" : "Undo (Ctrl+Z)");
            redo.getTooltip().setText(has && tl.canRedo() ? "Redo: " + tl.redoLabel() + " (Ctrl+Y)" : "Redo (Ctrl+Y)");
            for (Node n : new Node[] {tempo, beats, snap, loop, punch}) n.setDisable(!has);
            if (has) {
                Project p = tl.project();
                if (!tempo.isFocused()) tempo.getValueFactory().setValue(p.tempo);
                beats.getValueFactory().setValue(p.beatsPerBar);
                snap.setValue(tl.snapMode());
                loop.setSelected(p.loop.enabled);
            }
            punch.setSelected(studio.punchEnabled());
        } finally {
            updating = false;
        }
    }

    private void updateSettingsToggles() {
        updating = true;
        try {
            metronome.setSelected(studio.recorder().metronome());
            di.setSelected(studio.recorder().recordDi());
            countIn.getValueFactory().setValue(Math.min(4, studio.recorder().countInBars()));
            monitor.setSelected(ui.devices.monitoring());
        } finally {
            updating = false;
        }
        updateStatus();
    }

    private void updateStatus() {
        if (root == null) return;
        Timeline tl = timeline;
        if (!ui.busyText.get().isBlank()) {
            statusRight.setText(ui.busyText.get());
        } else if (tl != null && tl.selection().hasRange()) {
            statusRight.setText(String.format(Locale.ROOT, "Selection %s - %s  (%s)%s", Fx.timeMillis(tl.selection().rangeStart()), Fx.timeMillis(tl.selection().rangeEnd()),
                    Fx.timeMillis(tl.selection().rangeLength()), studio.punchEnabled() ? "  -  punch range" : ""));
        } else if (tl != null && tl.selection().clips().size() > 1) {
            statusRight.setText(tl.selection().clips().size() + " clips selected");
        } else {
            statusRight.setText(tl == null ? "" : String.format(Locale.ROOT, "%d tracks  -  %s", tl.project().tracks.size(), Fx.timeMillis(tl.length())));
        }
        if (tl == null) {
            statusLeft.setText("");
            return;
        }
        String armed = tl.project().armedTrack().map(t -> "Armed: " + t.name + (t.stereoInput ? " (stereo input 1+2, no rig)" : "")).orElse("No track is armed");
        statusLeft.setText(armed + "   |   " + ui.recordingSource() + "   |   " + (studio.recorder().recordDi() ? "DI is recorded with each take" : "DI off")
                + "   |   one source at a time");
    }

    private void frame() {
        SessionState s = ui.clock.session();
        Timeline tl = timeline;
        if (tl == null) return;
        double position = studio.sessionOwner() ? s.position() : 0.0;
        String b = tl.grid().format(position), t = Fx.timeMillis(position);
        if (!b.equals(bars.getText())) bars.setText(b);
        if (!t.equals(time.getText())) time.setText(t);
        boolean dirty = tl.project().dirty();
        if (dirty != dirtyMark.isVisible()) updateToolbar();
        // punch recording stops by itself once the range has been passed
        Studio.RecordState state = studio.recordState();
        if (state == Studio.RecordState.RECORDING && studio.activePlan() != null && studio.activePlan().punch() && !studio.activePlan().loopActive()
                && s.recording() && position > studio.activePlan().request().punchOut() + 0.25) {
            studio.stopRecording();
        }
    }

    // ------------------------------------------------------------------ actions
    private void toggleLoop(boolean on) {
        Timeline tl = timeline;
        if (tl == null) return;
        if (on && !tl.project().loop.valid()) {
            if (tl.selection().hasRange()) tl.setLoop(tl.selection().rangeStart(), tl.selection().rangeEnd());
            else tl.setLoop(0.0, tl.grid().secondsPerBar() * 4);
        }
        tl.setLoopEnabled(on);
        updateToolbar();
    }

    private void showOverlay(Node panel) {
        overlay.getChildren().setAll(panel);
        overlay.setVisible(true);
    }

    private void hideOverlay() {
        if (exportPanel != null && exportPanel.running()) return;
        if (reampPanel != null && reampPanel.running()) return;
        overlay.setVisible(false);
        overlay.getChildren().clear();
    }

    private void showExport() {
        if (timeline == null) return;
        exportPanel.prepare();
        showOverlay(exportPanel);
    }

    private void showReamp(String clipId) {
        Timeline tl = timeline;
        if (tl == null) return;
        Clip c = tl.project().clip(clipId).orElse(null);
        if (c == null) return;
        if (!c.hasDi()) {
            ui.shell().toast("This clip has no DI recording. Switch \"DI\" on in the toolbar before recording to be able to re-amp a take.", Shell.ToastKind.WARNING);
            return;
        }
        reampPanel.prepare(clipId);
        showOverlay(reampPanel);
    }

    /** Non-destructive re-amping: the DI goes on a new track with an insert rig. */
    private void diToNewTrack(String clipId) {
        Timeline tl = timeline;
        if (tl == null) return;
        RigModel rig = ui.rigs().map(RigLibrary::currentRig).orElseGet(() -> RigModel.defaultRig(ui.engine.description()));
        Track made = tl.placeDiOnNewTrack(clipId, rig);
        if (made == null) {
            ui.shell().toast("The DI could not be placed: the clip has no DI recording, or the project has the maximum number of tracks.", Shell.ToastKind.WARNING);
            return;
        }
        tl.clearClipSelection();
        tl.selectTrack(made.id);
        ui.shell().toast("The DI plays on \"" + made.name + "\" through its insert effects (" + (ui.rigs().isPresent() ? "a copy of the current guitar rig" : "the default rig")
                + "). Mute the original take to hear only the re-amped sound; use FX to change the tone.", Shell.ToastKind.SUCCESS);
    }

    private void splitAtPlayhead() {
        Timeline tl = timeline;
        if (tl == null) return;
        double position = studio.position();
        List<String> ids = tl.selection().clips();
        if (ids.isEmpty()) {  // nothing selected: every clip under the playhead
            ids = new java.util.ArrayList<>();
            for (Track t : tl.project().tracks) for (Clip c : t.clips) if (!c.muted && position > c.start && position < c.end()) ids.add(c.id);
        }
        if (tl.splitClips(ids, position).isEmpty()) ui.shell().toast("Move the playhead inside a clip to split it.", Shell.ToastKind.INFO);
    }

    private void registerShortcuts() {
        if (shortcutsRegistered) return;
        shortcutsRegistered = true;
        shortcut("recording.save", "Recording: save the project", new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN), ui::saveProject);
        shortcut("recording.undo", "Recording: undo", new KeyCodeCombination(KeyCode.Z, KeyCombination.CONTROL_DOWN), () -> { if (timeline != null && idle()) timeline.undo(); });
        shortcut("recording.redo", "Recording: redo", new KeyCodeCombination(KeyCode.Y, KeyCombination.CONTROL_DOWN), () -> { if (timeline != null && idle()) timeline.redo(); });
        shortcut("recording.split", "Recording: split at the playhead", new KeyCodeCombination(KeyCode.S), this::splitAtPlayhead);
        shortcut("recording.splitTool", "Recording: split tool on / off", new KeyCodeCombination(KeyCode.T), () -> {
            splitTool.setSelected(!splitTool.isSelected());
            timelineView.setSplitTool(splitTool.isSelected());
        });
        shortcut("recording.delete", "Recording: delete the selected clips", new KeyCodeCombination(KeyCode.DELETE), () -> { if (timeline != null) timeline.deleteClips(timeline.selection().clips()); });
        shortcut("recording.duplicate", "Recording: duplicate the selected clip", new KeyCodeCombination(KeyCode.D, KeyCombination.CONTROL_DOWN), () -> {
            if (timeline == null || timeline.selection().primaryClip() == null) return;
            Clip copy = timeline.duplicateClip(timeline.selection().primaryClip());
            if (copy != null) timeline.selectClip(copy.id, false);
        });
        shortcut("recording.selectAll", "Recording: select all clips", new KeyCodeCombination(KeyCode.A, KeyCombination.CONTROL_DOWN), () -> { if (timeline != null) timeline.selectAllClips(); });
        shortcut("recording.zoomIn", "Recording: zoom in", new KeyCodeCombination(KeyCode.EQUALS, KeyCombination.CONTROL_DOWN), () -> timelineView.zoomIn());
        shortcut("recording.zoomOut", "Recording: zoom out", new KeyCodeCombination(KeyCode.MINUS, KeyCombination.CONTROL_DOWN), () -> timelineView.zoomOut());
        shortcut("recording.zoomFit", "Recording: zoom to fit", new KeyCodeCombination(KeyCode.DIGIT0, KeyCombination.CONTROL_DOWN), () -> timelineView.zoomToFit());
        shortcut("recording.arm", "Recording: arm / disarm the selected track", new KeyCodeCombination(KeyCode.A), () -> {
            if (timeline != null) timeline.selectedTrack().ifPresent(t -> timeline.setArmed(t.id, !t.armed));
        });
        shortcut("recording.record", "Recording: record / stop recording", new KeyCodeCombination(KeyCode.R), ui::toggleRecord);
        shortcut("recording.loop", "Recording: loop on / off", new KeyCodeCombination(KeyCode.L), () -> { if (timeline != null) toggleLoop(!timeline.project().loop.enabled); });
        shortcut("recording.start", "Recording: go to the start", new KeyCodeCombination(KeyCode.HOME), studio::goToStart);
        shortcut("recording.end", "Recording: go to the end", new KeyCodeCombination(KeyCode.END), studio::goToEnd);
        shortcut("recording.addTrack", "Recording: add a track", new KeyCodeCombination(KeyCode.T, KeyCombination.CONTROL_DOWN), ui::addTrack);
        shortcut("recording.export", "Recording: export", new KeyCodeCombination(KeyCode.E, KeyCombination.CONTROL_DOWN), this::showExport);
    }

    private boolean idle() { return studio.recordState() == Studio.RecordState.IDLE; }

    /**
     * Registers a shortcut of this workspace. The shell scopes action ids that start with "recording." to the
     * RECORDING and PROJECTS screens; the action itself only runs while the timeline is showing without a dialog.
     */
    private void shortcut(String id, String description, KeyCodeCombination keys, Runnable action) {
        ui.shell().registerShortcut(id, description, keys, () -> {
            if (showing && root != null && !overlay.isVisible()) action.run();
        });
    }
}
