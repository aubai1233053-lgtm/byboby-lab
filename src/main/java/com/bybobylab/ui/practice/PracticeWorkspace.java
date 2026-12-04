package com.bybobylab.ui.practice;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.DrumState;
import com.bybobylab.audio.AudioTypes.LooperState;
import com.bybobylab.audio.EngineDescription.DrumPatternDesc;
import com.bybobylab.ui.tuner.TunerPanel;
import javafx.scene.layout.Region;

import com.bybobylab.audio.AudioTypes.MusicState;
import com.bybobylab.audio.Meters;
import com.bybobylab.practice.DrumService;
import com.bybobylab.practice.LooperService;
import com.bybobylab.practice.PracticeHost;
import com.bybobylab.tuner.TunerService;

import com.bybobylab.practice.PracticeHost.BackingTrack;
import com.bybobylab.practice.PracticeHost.RigChoice;
import com.bybobylab.practice.PracticeService;
import com.bybobylab.practice.PracticeTake;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.awt.Desktop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * PRACTICE: play along to a backing track. The backing track goes through the music path, the guitar
 * through the rig; both are mixed at the master bus with independent levels and meters. Sections can be
 * looped and slowed down (with the pitch preserved), a metronome is available, and performances are
 * recorded as separate takes that never contain the backing track.
 */
public final class PracticeWorkspace implements Workspace {
    private final AppContext context;
    private final PracticeService service;
    private final PracticeHost host;
    private final DrumService drums;
    private final LooperService looper;
    private final TunerService tuner;
    private final AudioEngine engine;
    private final AudioDeviceService devices;
    private final UiClock clock;
    private final PracticeTransport transport = new PracticeTransport();

    private VBox root, page;
    private ScrollPane scroll;
    private HBox tools;
    private final ToggleButton drumsToggle = Controls.ledToggle("DRUMS");
    private final HBox beatLamps = new HBox(5);
    private final Label barText = Controls.readout("Stopped");
    private final Button loopMain = new Button("●  RECORD");
    private final Button loopUndo = Controls.button("Undo", null);
    private final javafx.scene.control.ProgressBar loopProgress = new javafx.scene.control.ProgressBar(0);
    private final Label loopState = Controls.caption("");
    private final LevelMeter loopMeter = new LevelMeter(Orientation.HORIZONTAL);
    private WaveformSeekBar waveform;
    private final Label loaded = new Label("No backing track loaded");
    private final Label position = Controls.readout("0:00.000");
    private final Label loopText = Controls.readout("A --   B --");
    private final Label recordTime = new Label("0:00.0");
    private final Label recordInfo = Controls.caption("");
    private final Button playButton = Controls.primaryButton("Play", Icons.PLAY);
    private final ToggleButton loopToggle = Controls.ledToggle("LOOP");
    private final ToggleButton recordButton = Controls.ledToggle("●  RECORD TAKE");
    private final TableView<PracticeTake> history = new TableView<>();
    private final ListView<BackingTrack> results = new ListView<>();
    private final ComboBox<RigChoice> rigCombo = new ComboBox<>();
    private final Label rigName = Controls.readout("");
    private long reviewingTake = -1;
    private double loopA = -1, loopB = -1;
    private boolean wasPlaying;

    public PracticeWorkspace(AppContext context, PracticeService service, PracticeHost host, DrumService drums, LooperService looper, TunerService tuner) {
        this.context = context;
        this.service = service;
        this.host = host;
        this.drums = drums;
        this.looper = looper;
        this.tuner = tuner;
        this.engine = context.engine();
        this.devices = context.devices();
        this.clock = context.get(UiClock.class);
    }

    @Override public String id() { return "practice"; }

    @Override public String title() { return "PRACTICE"; }

    @Override public String iconPath() { return Icons.PRACTICE; }

    @Override public int order() { return 400; }

    @Override public TransportController transport() { return transport; }

    @Override
    public Node content() {
        if (root == null) build();
        return root;
    }

    @Override
    public void onShown() {
        service.activate();
        drums.activate();
        looper.activate();
        drumsToggle.setSelected(drums.on());
        host.current().ifPresent(this::showLoaded);
        refreshRigs();
        refreshHistory();
    }

    @Override
    public void onHidden() {
        // speed and loop belong to practice mode: the music player returns to normal playback elsewhere
        service.deactivate();
        drums.deactivate();   // drums stop, loop playback stops (the loop is kept)
        looper.deactivate();
        drumsToggle.setSelected(false);
    }

    private Shell shell() { return context.get(Shell.class); }

    // ------------------------------------------------------------------ layout
    private void build() {
        waveform = new WaveformSeekBar();
        Label title = Controls.title("Practice");
        Label subtitle = Controls.caption("Backing track and guitar are mixed at the output only: the backing track never passes through the guitar effects and is never recorded into a take.");
        HBox.setHgrow(subtitle, Priority.ALWAYS);

        tools = new HBox(14, buildTuner(), buildRhythm(), buildLooper());
        tools.setFillHeight(true);
        HBox lower = new HBox(14, buildMix(), buildGuitar(), buildRecord());
        lower.setFillHeight(true);
        page = new VBox(14, new VBox(2, title, subtitle), buildBacking(), tools, lower, buildHistory());
        scroll = new ScrollPane(page);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        root = new VBox(scroll);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        root.getStyleClass().addAll("workspace", "practice");

        clock.whileShowing(root, this::frame);
        context.events().subscribe(AudioDeviceService.EngineStarted.class, Fx.onFx(e -> host.current().ifPresent(this::showLoaded)));
    }

    private Node buildBacking() {
        TextField search = new TextField();
        search.setPromptText(host.hasLibrary() ? "Search the music library for a backing track..." : "The music library is not available - use Open file");
        search.getStyleClass().add("search-field");
        search.setDisable(!host.hasLibrary());
        HBox.setHgrow(search, Priority.ALWAYS);
        Fx.Debouncer debounce = new Fx.Debouncer(220);
        search.textProperty().addListener((o, a, text) -> debounce.request(() -> runSearch(text)));
        Button open = Controls.button("Open file...", Icons.FOLDER_OPEN);
        open.setTooltip(new Tooltip(host.hasLibrary() ? "Use any audio file as backing track. It is added to the music library." : "Use any audio file as backing track."));
        open.setOnAction(e -> Dialogs.openFile(shell().window(), "Choose a backing track",
                Path.of(context.settings().getString(SettingKeys.MUSIC_FOLDER, com.bybobylab.app.AppPaths.defaultMusicDir().toString())), Dialogs.AUDIO_FILES)
                .ifPresent(p -> load(new BackingTrack(p, stripExtension(p.getFileName().toString()), "", 0))));

        results.setPrefHeight(118);
        results.setPlaceholder(new Label(host.hasLibrary() ? "No matching tracks. Import music in the MUSIC workspace, or open a file." : "Open an audio file to use it as backing track."));
        results.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(BackingTrack item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.display() + (item.durationSeconds() > 0 ? "   " + Fx.time(item.durationSeconds()) : ""));
            }
        });
        results.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && results.getSelectionModel().getSelectedItem() != null) load(results.getSelectionModel().getSelectedItem());
        });
        Button use = Controls.button("Load selected", Icons.CHECK);
        use.disableProperty().bind(results.getSelectionModel().selectedItemProperty().isNull());
        use.setOnAction(e -> load(results.getSelectionModel().getSelectedItem()));

        loaded.getStyleClass().add("practice-loaded");
        playButton.setOnAction(e -> togglePlay());
        Button toStart = Controls.iconButton(Icons.PREVIOUS, "Back to the start (or to loop point A)");
        toStart.setOnAction(e -> transport.previous());
        position.getStyleClass().add("readout-large");
        HBox transportRow = Controls.row(10, playButton, toStart, position, Controls.spacer(), loaded);

        Button setA = new Button("Set A"), setB = new Button("Set B"), clear = new Button("Clear");
        setA.setTooltip(new Tooltip("Loop start = current position"));
        setB.setTooltip(new Tooltip("Loop end = current position"));
        setA.setOnAction(e -> {
            loopA = clock.music().position();
            applyLoop(loopToggle.isSelected());
        });
        setB.setOnAction(e -> {
            loopB = clock.music().position();
            if (loopA < 0) loopA = 0;
            loopToggle.setSelected(true);
            applyLoop(true);
        });
        clear.setOnAction(e -> {
            loopA = loopB = -1;
            loopToggle.setSelected(false);
            applyLoop(false);
        });
        loopToggle.setOnAction(e -> applyLoop(loopToggle.isSelected()));
        HBox loopRow = Controls.row(8, Controls.heading("Loop section"), setA, setB, loopToggle, clear, loopText,
                Controls.caption("Tip: drag across the waveform with the right mouse button (or Shift + drag) to mark a section."));

        Slider speed = new Slider(PracticeService.MIN_SPEED * 100, PracticeService.MAX_SPEED * 100, service.speed() * 100);
        speed.setMajorTickUnit(25);
        speed.setMinorTickCount(4);
        speed.setShowTickMarks(true);
        speed.setShowTickLabels(true);
        speed.setPrefWidth(320);
        Label speedText = Controls.readout(Math.round(service.speed() * 100) + " %");
        ToggleButton keepPitch = Controls.ledToggle("KEEP PITCH");
        keepPitch.setSelected(service.preservePitch());
        keepPitch.setTooltip(new Tooltip("On: slower or faster at the original pitch (time stretching). Off: tape-style, the pitch follows the speed."));
        Runnable applySpeed = () -> {
            double value = Math.round(speed.getValue() / 5.0) * 5.0;  // 5 % steps
            speedText.setText(Math.round(value) + " %");
            service.setSpeed(value / 100.0, keepPitch.isSelected());
        };
        speed.valueProperty().addListener((o, a, b) -> applySpeed.run());
        keepPitch.setOnAction(e -> applySpeed.run());
        Button normal = new Button("100 %");
        normal.setOnAction(e -> speed.setValue(100));
        HBox speedRow = Controls.row(10, Controls.heading("Playback speed"), speed, speedText, keepPitch, normal);

        if (host.hasLibrary()) {
            runSearch("");
        } else {  // nothing to list without a library: only "Open file" is offered
            Fx.setShown(results, false);
            Fx.setShown(use, false);
        }
        return Controls.panel("Backing track", Controls.row(8, search, use, open), results, transportRow, waveform, loopRow, speedRow);
    }

    private Node buildMix() {
        Slider backing = Controls.fader(Orientation.VERTICAL);
        backing.setValue(host.backingVolume());
        backing.setPrefHeight(150);
        backing.valueProperty().addListener((o, a, v) -> host.setBackingVolume(v.doubleValue()));
        LevelMeter bl = meter(), br = meter();
        Slider guitar = Controls.fader(Orientation.VERTICAL);
        guitar.setValue(Fx.dbToFader(devices.guitarVolumeDb()));
        guitar.setPrefHeight(150);
        Label guitarDb = Controls.readout(Fx.db(devices.guitarVolumeDb()));
        guitar.valueProperty().addListener((o, a, v) -> {
            double db = Fx.faderToDb(v.doubleValue());
            devices.setGuitarVolumeDb(db);
            guitarDb.setText(Fx.db(db));
        });
        LevelMeter gl = meter(), gr = meter();
        clock.whileShowing(bl, () -> {
            bl.update(clock.meter(Meters.MUSIC_L));
            br.update(clock.meter(Meters.MUSIC_R));
            gl.update(clock.meter(Meters.GUITAR_L));
            gr.update(clock.meter(Meters.GUITAR_R));
        });
        VBox backingStrip = strip("BACKING", backing, bl, br, Controls.readout(""));
        VBox guitarStrip = strip("GUITAR", guitar, gl, gr, guitarDb);
        HBox strips = new HBox(18, backingStrip, guitarStrip);
        strips.setAlignment(Pos.CENTER);
        VBox panel = Controls.panel("Mix", strips, Controls.caption("Independent levels;\nthe master volume is in the transport bar."));
        panel.setMinWidth(230);
        return panel;
    }

    private static LevelMeter meter() {
        LevelMeter m = new LevelMeter(Orientation.VERTICAL);
        m.setPrefSize(9, 150);
        return m;
    }

    private static VBox strip(String name, Slider fader, LevelMeter left, LevelMeter right, Label readout) {
        HBox body = new HBox(8, fader, new HBox(2, left, right));
        body.setAlignment(Pos.CENTER);
        VBox box = new VBox(6, Controls.heading(name), body, readout);
        box.setAlignment(Pos.TOP_CENTER);
        return box;
    }

    private Node buildGuitar() {
        rigCombo.setPrefWidth(230);
        rigCombo.setPromptText("Choose a guitar preset");
        rigCombo.setOnAction(e -> {
            RigChoice c = rigCombo.getValue();
            if (c != null && host.loadRigPreset(c.id())) rigName.setText(host.currentRigName());
        });
        Button openGuitar = Controls.button("Edit tone", Icons.GUITAR);
        openGuitar.setOnAction(e -> shell().show("guitar"));
        ToggleButton monitoring = Controls.ledToggle("MONITORING");
        monitoring.setSelected(devices.monitoring());
        monitoring.setOnAction(e -> devices.setMonitoring(monitoring.isSelected()));
        LevelMeter input = new LevelMeter(Orientation.HORIZONTAL);
        input.setPrefSize(220, 12);
        Label inputDb = Controls.readout("-∞ dBFS");
        Label clip = Controls.chip("CLIP", "danger");
        Label inputState = Controls.caption("");
        clock.whileShowing(input, () -> {
            input.update(clock.meter(Meters.INPUT_PEAK));
            if (clock.meter(Meters.INPUT_CLIP) > 0.5f) input.flagClip();
            clip.setOpacity(input.clipped() ? 1.0 : 0.2);
            if (clock.frame() % 5 != 0) return;
            inputDb.setText(input.peakHoldDb() <= -100 ? "-∞ dBFS" : String.format(Locale.ROOT, "%.1f dBFS", input.peakHoldDb()));
            AudioStatus s = clock.statusProperty().get();
            inputState.setText(!s.running() ? "Audio engine stopped - open SETTINGS > Audio."
                    : (!s.hasInput() ? "No input device open - the guitar cannot be heard or recorded." : "Input: " + s.inputName() + ", channel " + (devices.inputChannel() + 1)));
            monitoring.setSelected(devices.monitoring());
        });
        VBox panel = Controls.panel("Guitar", Controls.row(8, rigCombo, openGuitar), Controls.row(8, Controls.caption("Live rig:"), rigName),
                Controls.heading("Input level"), Controls.row(8, input, inputDb, clip), inputState, monitoring);
        HBox.setHgrow(panel, Priority.ALWAYS);
        return panel;
    }

    // ------------------------------------------------------------------ practice tools
    private Node buildTuner() {
        VBox panel = Controls.panel("Tuner", TunerPanel.forContext(context, true));
        panel.setMinWidth(270);
        panel.setPrefWidth(340);
        HBox.setHgrow(panel, Priority.SOMETIMES);
        return panel;
    }

    private Node buildRhythm() {
        ToggleButton metronome = Controls.ledToggle("METRONOME");
        metronome.setSelected(service.metronomeOn());
        metronome.setTooltip(new Tooltip("A click on every beat. While the drums play it clicks on their beats."));
        Knob tempo = new Knob("TEMPO", 40, 240, service.tempo(), 52).integer(true).unit("BPM")
                .tooltip("One tempo for the metronome and the drums. In 6/8 it counts eighth notes.");
        Knob click = new Knob("CLICK", -30, 6, service.metronomeDb(), 40).unit("dB").decimals(0).tooltip("Level of the metronome click");
        Runnable applyMetronome = () -> service.setMetronome(metronome.isSelected(), tempo.getValue(), click.getValue());
        metronome.setOnAction(e -> applyMetronome.run());
        tempo.setOnUserChange(v -> applyMetronome.run());
        click.setOnUserChange(v -> applyMetronome.run());

        drumsToggle.setTooltip(new Tooltip("Start the drums from the top of a bar, or stop them"));
        drumsToggle.setOnAction(e -> {
            if (drumsToggle.isSelected() && !clock.statusProperty().get().running())
                shell().toast("No audio device is running, so the drums cannot be heard. Open SETTINGS > Audio.", Shell.ToastKind.WARNING);
            drums.setOn(drumsToggle.isSelected());
            drumsToggle.setSelected(drums.on());
        });
        ToggleButton fills = Controls.ledToggle("FILLS");
        fills.setSelected(drums.fills());
        fills.setTooltip(new Tooltip("A drum fill at the end of every fourth bar, and a crash on the bar after it"));
        fills.setOnAction(e -> drums.setFills(fills.isSelected()));
        Knob drumLevel = new Knob("DRUMS", DrumService.MIN_DB, DrumService.MAX_DB, drums.volumeDb(), 40).unit("dB").decimals(0).tooltip("Level of the drums");
        drumLevel.setOnUserChange(drums::setVolumeDb);

        ComboBox<DrumPatternDesc> pattern = new ComboBox<>();
        pattern.getItems().setAll(drums.patterns());
        pattern.setMaxWidth(Double.MAX_VALUE);
        pattern.setCellFactory(v -> patternCell());
        pattern.setButtonCell(patternCell());
        Label summary = Controls.caption("");
        summary.setMinHeight(30);
        if (drums.pattern() != null) {
            pattern.setValue(drums.pattern());
            summary.setText(drums.pattern().summary());
        }
        pattern.setOnAction(e -> {
            if (pattern.getValue() == null) return;
            drums.setPattern(pattern.getValue().id());
            summary.setText(pattern.getValue().summary());
        });
        pattern.setDisable(!drums.available());
        drumsToggle.setDisable(!drums.available());

        beatLamps.setAlignment(Pos.CENTER_LEFT);
        beatLamps.getStyleClass().add("beat-lamps");
        barText.setMinWidth(Region.USE_PREF_SIZE);
        HBox beatRow = new HBox(10, beatLamps, Controls.spacer(), barText);
        beatRow.setAlignment(Pos.CENTER_LEFT);

        HBox switches = new HBox(6, metronome, drumsToggle, fills);
        switches.setMinWidth(Region.USE_PREF_SIZE);
        HBox knobs = new HBox(12, tempo, click, drumLevel);
        knobs.setAlignment(Pos.CENTER);
        VBox panel = Controls.panel("Rhythm", knobs, switches, pattern, summary, beatRow,
                Controls.caption("Click and drums are heard, not recorded. They stop when you leave PRACTICE."));
        panel.setMinWidth(268);
        panel.setPrefWidth(330);
        HBox.setHgrow(panel, Priority.SOMETIMES);
        return panel;
    }

    private static ListCell<DrumPatternDesc> patternCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(DrumPatternDesc item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.name() + (item.beatsPerBar() == 4 ? "" : "   (" + item.beatsPerBar() + "/8)"));
            }
        };
    }

    private Node buildLooper() {
        loopMain.getStyleClass().add("looper-main");
        loopMain.setMaxWidth(Double.MAX_VALUE);
        loopMain.setMinHeight(46);
        loopMain.setOnAction(e -> pressLooper());
        Button stop = Controls.button("Stop", Icons.STOP);
        stop.setTooltip(new Tooltip("Stop playback (or finish recording). The loop is kept."));
        stop.setOnAction(e -> looper.stop());
        loopUndo.setTooltip(new Tooltip("Take back the last overdub. Pressed again, it puts it back."));
        loopUndo.setOnAction(e -> looper.undo());
        Button clear = Controls.button("Clear", Icons.TRASH);
        clear.setTooltip(new Tooltip("Throw the loop away"));
        clear.setOnAction(e -> looper.clear());
        HBox buttons = new HBox(6, stop, loopUndo, clear);
        buttons.setMinWidth(Region.USE_PREF_SIZE);

        Knob level = new Knob("LEVEL", LooperService.MIN_DB, LooperService.MAX_DB, looper.levelDb(), 40).unit("dB").decimals(0).tooltip("Loop playback level");
        level.setOnUserChange(looper::setLevelDb);
        ToggleButton sync = Controls.ledToggle("SYNC TO DRUMS");
        sync.setSelected(looper.sync());
        sync.setTooltip(new Tooltip("While the drums play: start on the next bar line and make the loop a whole number of bars"));
        sync.setOnAction(e -> looper.setSync(sync.isSelected()));
        HBox syncBox = new HBox(sync);
        syncBox.setMinWidth(Region.USE_PREF_SIZE);
        loopMeter.setPrefSize(120, 10);
        loopMeter.setMinWidth(60);
        HBox.setHgrow(loopMeter, Priority.ALWAYS);
        VBox side = new VBox(8, syncBox, new HBox(6, Controls.heading("Out"), loopMeter));
        side.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(side, Priority.ALWAYS);
        HBox settingsRow = new HBox(12, level, side);
        settingsRow.setAlignment(Pos.CENTER_LEFT);

        loopProgress.setMaxWidth(Double.MAX_VALUE);
        loopProgress.setProgress(0);
        loopState.getStyleClass().add("looper-state");
        VBox panel = Controls.panel("Looper", loopMain, buttons, loopProgress, loopState, settingsRow,
                Controls.caption("Records your guitar after the effects, up to 60 s. The loop is not part of takes."));
        panel.setMinWidth(262);
        panel.setPrefWidth(330);

        HBox.setHgrow(panel, Priority.SOMETIMES);
        return panel;
    }

    private void pressLooper() {
        AudioStatus s = clock.statusProperty().get();
        LooperState state = looper.state();
        boolean empty = state.state() == LooperState.NO_MEMORY || state.state() == LooperState.EMPTY;
        if (!s.running()) {
            shell().toast("No audio device is running. Open SETTINGS > Audio and apply your interface.", Shell.ToastKind.WARNING);
            return;
        }
        if (empty && !s.hasInput()) {
            shell().toast("No input device is open, so the looper would record silence. Select your interface in SETTINGS > Audio.", Shell.ToastKind.WARNING);
            return;
        }
        Fx.then(looper.press(), error -> {
            if (!error.isEmpty()) shell().error("The looper could not start: " + error);
        }, error -> shell().error("The looper could not start: " + error.getMessage()));
    }

    /** Looper button, state line, progress and meter; drum beat lamps. Once per display frame. */
    private void updateTools() {
        LooperState s = looper.state();
        String text, style;
        int st = s.state();
        if (s.waiting() == LooperState.WAIT_RECORD || s.waiting() == LooperState.WAIT_PLAY) {
            text = "WAITING FOR THE BAR";
            style = "waiting";
        } else if (st == LooperState.RECORDING) {
            text = s.waiting() == LooperState.WAIT_CLOSE ? "CLOSING AT THE BAR END" : "▶  PLAY";
            style = s.waiting() == LooperState.WAIT_CLOSE ? "waiting" : "recording";
        } else if (st == LooperState.PLAYING) {
            text = "+  OVERDUB";
            style = "playing";
        } else if (st == LooperState.OVERDUBBING) {
            text = "▶  PLAY";
            style = "overdubbing";
        } else if (st == LooperState.STOPPED) {
            text = "▶  PLAY";
            style = "stopped";
        } else {
            text = "●  RECORD";
            style = "empty";
        }
        if (!text.equals(loopMain.getText())) loopMain.setText(text);
        if (!loopMain.getStyleClass().contains(style)) {
            loopMain.getStyleClass().removeAll("waiting", "recording", "playing", "overdubbing", "stopped", "empty");
            loopMain.getStyleClass().add(style);
        }
        String length = Fx.number(s.length(), 1) + " s";
        loopState.setText(switch (st) {
            case LooperState.RECORDING -> "Recording " + Fx.number(s.recorded(), 1) + " s"
                    + (s.waiting() == LooperState.WAIT_CLOSE ? " - the loop closes on the bar line" : " - press PLAY to close the loop");
            case LooperState.PLAYING -> "Loop " + length + " - playing" + (s.busy() ? " (undoing...)" : "");
            case LooperState.OVERDUBBING -> "Loop " + length + " - overdubbing: play over it";
            case LooperState.STOPPED -> "Loop " + length + " - stopped. PLAY starts it from the top.";
            default -> s.waiting() == LooperState.WAIT_RECORD ? "Recording starts on the next bar line of the drums."
                    : "Empty. Press RECORD and play; press again to close the loop.";
        });
        double progress = st == LooperState.RECORDING ? s.recorded() / Math.max(1, s.capacity())
                : s.hasLoop() && s.length() > 0 ? s.position() / s.length() : 0;
        loopProgress.setProgress(Math.max(0, Math.min(1, progress)));
        loopUndo.setText(s.canRedo() ? "Redo" : "Undo");
        loopUndo.setDisable(s.busy() || !(s.canUndo() || s.canRedo()));
        Integer loopIndex = engine.description().meters().get("looper");
        if (loopIndex != null) loopMeter.update(clock.meter(loopIndex));

        DrumState d = engine.drumsState();
        int beats = Math.max(1, d.beatsPerBar());
        if (beatLamps.getChildren().size() != beats) {
            beatLamps.getChildren().clear();
            for (int i = 0; i < beats; i++) {
                Region lamp = new Region();
                lamp.getStyleClass().addAll("beat-lamp", i == 0 ? "first" : "other");
                beatLamps.getChildren().add(lamp);
            }
        }
        for (int i = 0; i < beats; i++) {
            Node lamp = beatLamps.getChildren().get(i);
            boolean lit = d.running() && d.beat() == i;
            if (lit != lamp.getStyleClass().contains("lit")) {
                if (lit) lamp.getStyleClass().add("lit");
                else lamp.getStyleClass().remove("lit");
            }
        }
        barText.setText(d.running() ? "Bar " + (d.bar() + 1) : "Stopped");
        if (drumsToggle.isSelected() != drums.on()) drumsToggle.setSelected(drums.on());
    }

    // ------------------------------------------------------------------ verification screenshots
    @Override
    public List<String> screenshotStates() { return List.of("tools"); }

    @Override
    public void showScreenshotState(String state) {
        content();
        if (!"tools".equals(state)) return;
        javafx.application.Platform.runLater(() -> {
            double viewport = scroll.getViewportBounds().getHeight();
            double range = page.getHeight() - viewport;
            if (range > 0) scroll.setVvalue(Math.min(1, tools.getBoundsInParent().getMinY() / range));
        });
    }

    private Node buildRecord() {
        recordButton.getStyleClass().add("record");
        recordButton.setMinHeight(40);
        recordButton.setMaxWidth(Double.MAX_VALUE);
        recordButton.setOnAction(e -> toggleRecord());
        recordTime.getStyleClass().add("readout-large");
        boolean di = context.settings().getBoolean(SettingKeys.RECORDING_RECORD_DI, true);
        Label what = Controls.caption("Records the processed guitar" + (di ? " and the dry DI signal" : "") + " as WAV. Change this in SETTINGS > Recording.");
        Label where = Controls.caption("Folder: " + service.practiceFolder());
        VBox panel = Controls.panel("Record performance", recordButton, recordTime, recordInfo, what, where);
        panel.setMinWidth(260);
        panel.setMaxWidth(320);
        return panel;
    }

    private Node buildHistory() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd  HH:mm", Locale.ROOT);
        history.getColumns().add(column("Recorded", 140, t -> format.format(new Date(t.createdAt()))));
        history.getColumns().add(column("Backing track", 280, t -> t.backingTitle().isEmpty() ? "(none)" : t.backingTitle()));
        history.getColumns().add(column("Length", 70, t -> Fx.time(t.seconds())));
        history.getColumns().add(column("Guitar preset", 160, PracticeTake::rigName));
        history.getColumns().add(column("Speed", 60, t -> Math.round(t.speed() * 100) + " %"));
        history.getColumns().add(column("DI", 40, t -> t.diPath() != null ? "yes" : "-"));
        history.getColumns().add(column("Note", 220, PracticeTake::note));
        history.setPlaceholder(new Label("No takes yet. Load a backing track, press RECORD TAKE and play."));
        history.setPrefHeight(210);
        history.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        Button play = Controls.button("Play take", Icons.PLAY);
        Button stop = Controls.button("Stop", Icons.STOP);
        Button note = Controls.button("Note...", Icons.EDIT);
        Button send = Controls.button("Send to new project", Icons.PROJECTS);
        Button folder = Controls.button("Show in folder", Icons.FOLDER_OPEN);
        Button delete = Controls.button("Delete", Icons.TRASH);
        delete.getStyleClass().add("danger");
        for (Button b : List.of(play, note, folder, delete)) b.disableProperty().bind(history.getSelectionModel().selectedItemProperty().isNull());
        send.setDisable(!host.canSendToProject());
        if (!host.canSendToProject()) send.setTooltip(new Tooltip("The recording module is not available"));
        else send.disableProperty().bind(history.getSelectionModel().selectedItemProperty().isNull());
        play.setOnAction(e -> review(history.getSelectionModel().getSelectedItem()));
        stop.setOnAction(e -> stopReview());
        note.setOnAction(e -> {
            PracticeTake t = history.getSelectionModel().getSelectedItem();
            Dialogs.prompt(shell().window(), "Take note", "Note", t.note()).ifPresent(text -> {
                service.setNote(t, text);
                refreshHistory();
            });
        });
        send.setOnAction(e -> sendToProject(history.getSelectionModel().getSelectedItem()));
        folder.setOnAction(e -> reveal(history.getSelectionModel().getSelectedItem()));
        delete.setOnAction(e -> {
            PracticeTake t = history.getSelectionModel().getSelectedItem();
            if (Dialogs.confirm(shell().window(), "Delete take", "Delete this take and its audio files? This cannot be undone.", "Delete")) {
                if (reviewingTake == t.id()) stopReview();
                service.deleteTake(t, true);
                refreshHistory();
            }
        });
        Label hint = Controls.caption("\"Play take\" replays the guitar together with the backing track from where it was recorded (takes made at 100 % speed), "
                + "using the session player; the guitar alone otherwise.");
        return Controls.panel("Practice recording history", history, Controls.row(8, play, stop, note, send, folder, delete), hint);
    }

    private static TableColumn<PracticeTake, String> column(String title, double width, java.util.function.Function<PracticeTake, String> value) {
        TableColumn<PracticeTake, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    // ------------------------------------------------------------------ behaviour
    private void runSearch(String text) {
        Fx.then(context.executors().onIo(() -> host.search(text == null ? "" : text.trim(), 200)), list -> results.getItems().setAll(list));
    }

    private void load(BackingTrack track) {
        if (track == null) return;
        if (service.recording()) {
            shell().toast("Stop the take before changing the backing track.", Shell.ToastKind.WARNING);
            return;
        }
        loaded.setText("Loading " + track.display() + "...");
        Fx.then(host.cue(track), error -> {
            if (!error.isEmpty()) {
                loaded.setText("No backing track loaded");
                shell().error("The backing track could not be loaded: " + error);
                return;
            }
            loopA = loopB = -1;
            loopToggle.setSelected(false);
            service.clearLoop();
            service.activate();  // a newly opened file starts at normal speed in the engine
            host.current().ifPresent(this::showLoaded);
        }, error -> shell().error("The backing track could not be loaded: " + error.getMessage()));
    }

    private void showLoaded(BackingTrack track) {
        loaded.setText(track.display());
        transport.title.set(track.display());
        waveform.setTrack(track.path());
    }

    private void togglePlay() {
        if (host.current().isEmpty()) {
            shell().toast("Load a backing track first (search the library or open a file).", Shell.ToastKind.INFO);
            return;
        }
        if (!clock.statusProperty().get().running()) {
            shell().toast("No audio device is running. Open SETTINGS > Audio and apply a device.", Shell.ToastKind.WARNING);
            return;
        }
        if (clock.music().playing()) host.pause();
        else {
            stopReview();
            host.play();
        }
    }

    private void applyLoop(boolean on) {
        boolean valid = loopA >= 0 && loopB > loopA;
        service.setLoop(on && valid, Math.max(0, loopA), Math.max(0, loopB));
        loopToggle.setSelected(service.loopOn());
        loopText.setText("A " + (loopA >= 0 ? Fx.timeMillis(loopA) : "--") + "   B " + (loopB >= 0 ? Fx.timeMillis(loopB) : "--"));
        if (on && !valid) shell().toast("Mark both loop points first: Set A, then Set B (B after A).", Shell.ToastKind.INFO);
    }

    private void toggleRecord() {
        if (service.recording()) {
            recordButton.setDisable(true);
            Fx.then(service.stopTake(), take -> {
                recordButton.setDisable(false);
                recordButton.setSelected(false);
                transport.recording.set(false);
                if (take.isPresent()) {
                    shell().toast("Take saved: " + take.get().audiblePath().getFileName(), Shell.ToastKind.SUCCESS);
                    refreshHistory();
                } else {
                    shell().toast("Nothing was recorded (the take was too short).", Shell.ToastKind.WARNING);
                }
                recordInfo.setText("");
            }, error -> {
                recordButton.setDisable(false);
                recordButton.setSelected(false);
                transport.recording.set(false);
                shell().error("Stopping the take failed: " + error.getMessage());
            });
            return;
        }
        AudioStatus s = clock.statusProperty().get();
        if (!s.hasInput()) {
            recordButton.setSelected(false);
            shell().toast(s.running() ? "No input device is open. Select your interface as input in SETTINGS > Audio." : "No audio device is running. Open SETTINGS > Audio.",
                    Shell.ToastKind.WARNING);
            return;
        }
        stopReview();
        Optional<BackingTrack> backing = host.current();
        recordButton.setDisable(true);
        Fx.then(service.startTake(backing.map(BackingTrack::path).orElse(null), backing.map(BackingTrack::display).orElse(""), host.currentRigName()), r -> {
            recordButton.setDisable(false);
            recordButton.setSelected(r.ok());
            transport.recording.set(r.ok());
            if (!r.ok()) {
                shell().error("Recording could not start: " + r.error());
                return;
            }
            recordInfo.setText(backing.isPresent() ? "Recording the guitar - the backing track is not recorded." : "Recording the guitar (no backing track loaded).");
            if (backing.isPresent() && !clock.music().playing()) host.play();  // recording a performance starts the backing track
        }, error -> {
            recordButton.setDisable(false);
            recordButton.setSelected(false);
            shell().error("Recording could not start: " + error.getMessage());
        });
    }

    private void review(PracticeTake take) {
        if (take == null) return;
        if (service.recording()) return;
        if (take.audiblePath() == null || !Files.isRegularFile(take.audiblePath())) {
            shell().error("The audio file of this take no longer exists.");
            return;
        }
        if (!clock.statusProperty().get().running()) {
            shell().toast("No audio device is running. Open SETTINGS > Audio and apply a device.", Shell.ToastKind.WARNING);
            return;
        }
        host.pause();
        boolean withBacking = PracticeService.canReviewWithBacking(take);
        String session = PracticeService.reviewSessionJson(take, 1.0, Math.pow(host.backingVolume(), 2));
        Fx.then(context.executors().onAudioControl(() -> {
            var loaded = engine.sessionLoad(session);
            if (loaded.ok()) {
                engine.sessionSetLoop(false, 0, 0);
                engine.sessionSeek(0);
                engine.sessionPlay();
            }
            return loaded;
        }), result -> {
            if (!result.ok()) {
                shell().error("The take could not be played: " + result.error());
                return;
            }
            reviewingTake = take.id();
            shell().toast(withBacking ? "Playing the take with its backing track" : "Playing the take on its own", Shell.ToastKind.INFO);
        });
    }

    private void stopReview() {
        if (reviewingTake < 0) return;
        reviewingTake = -1;
        engine.sessionStop();
    }

    private void sendToProject(PracticeTake take) {
        if (take == null) return;
        String suggested = (take.backingTitle().isEmpty() ? "Practice" : take.backingTitle()) + " - take";
        Dialogs.prompt(shell().window(), "Send to new project", "Project name", suggested).ifPresent(name ->
                Fx.then(host.sendToNewProject(name, take), created -> {
                    shell().toast("Project \"" + created + "\" created.", Shell.ToastKind.SUCCESS);
                    shell().show("recording");
                }, error -> shell().error("The project could not be created: " + error.getMessage())));
    }

    private void reveal(PracticeTake take) {
        if (take == null || take.audiblePath() == null) return;
        context.executors().io().execute(() -> {
            try {
                Desktop.getDesktop().open(take.audiblePath().getParent().toFile());
            } catch (Exception e) {
                shell().error("Could not open the folder.");
            }
        });
    }

    private void refreshHistory() {
        Fx.then(context.executors().onIo(service::takes), list -> {
            PracticeTake selected = history.getSelectionModel().getSelectedItem();
            history.getItems().setAll(list);
            if (selected != null) list.stream().filter(t -> t.id() == selected.id()).findFirst().ifPresent(t -> history.getSelectionModel().select(t));
        });
    }

    private void refreshRigs() {
        List<RigChoice> presets = host.rigPresets();
        rigCombo.getItems().setAll(presets);
        rigCombo.setDisable(presets.isEmpty());
        if (presets.isEmpty()) rigCombo.setPromptText("Guitar presets are not available");
        rigName.setText(host.currentRigName().isEmpty() ? "-" : host.currentRigName());
    }

    /** Once per display frame while the workspace is showing. */
    private void frame() {
        updateTools();
        MusicState m = clock.music();
        position.setText(Fx.timeMillis(m.position()));
        if (m.playing() != wasPlaying) {
            wasPlaying = m.playing();
            playButton.setText(wasPlaying ? "Pause" : "Play");
            playButton.setGraphic(Icons.of(wasPlaying ? Icons.PAUSE : Icons.PLAY, 14));
        }
        transport.playing.set(m.playing());
        transport.position.set(m.position());
        transport.duration.set(m.duration());
        waveform.setPlayback(m.position(), m.duration(), service.loopOn() ? service.loopStart() : loopA, service.loopOn() ? service.loopEnd() : loopB, service.loopOn());
        if (service.recording()) recordTime.setText(Fx.timeMillis(service.recordingSeconds()).substring(0, Fx.timeMillis(service.recordingSeconds()).length() - 2));
        if (reviewingTake >= 0 && !clock.session().playing() && clock.frame() % 15 == 0) reviewingTake = -1;
        if (clock.frame() % 30 == 0) rigName.setText(host.currentRigName().isEmpty() ? "-" : host.currentRigName());
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ------------------------------------------------------------------ waveform with playhead and loop region
    private final class WaveformSeekBar extends javafx.scene.layout.Region {
        private final javafx.scene.canvas.Canvas canvas = new javafx.scene.canvas.Canvas();
        private float[] peaks = new float[0];
        private Path path;
        private double pos, length, a = -1, b = -1;
        private boolean loop;
        private double dragStart = -1;

        WaveformSeekBar() {
            getChildren().add(canvas);
            setMinHeight(96);
            setPrefHeight(96);
            getStyleClass().add("well");
            widthProperty().addListener((o, x, y) -> resize());
            heightProperty().addListener((o, x, y) -> resize());
            setOnMousePressed(e -> {
                if (length <= 0) return;
                boolean region = e.isSecondaryButtonDown() || e.isShiftDown();
                double t = e.getX() / Math.max(1, getWidth()) * length;
                if (region) dragStart = t;
                else host.seek(Math.max(0, Math.min(length, t)));
            });
            setOnMouseDragged(e -> {
                if (length <= 0) return;
                double t = Math.max(0, Math.min(length, e.getX() / Math.max(1, getWidth()) * length));
                if (dragStart >= 0) {
                    loopA = Math.min(dragStart, t);
                    loopB = Math.max(dragStart, t);
                    applyLoopText();
                } else {
                    host.seek(t);
                }
            });
            setOnMouseReleased(e -> {
                if (dragStart >= 0) {
                    dragStart = -1;
                    loopToggle.setSelected(loopB - loopA >= 0.25);
                    applyLoop(loopToggle.isSelected());
                }
            });
            Tooltip.install(this, new Tooltip("Click or drag to seek. Right-drag or Shift + drag to mark a loop section."));
        }

        private void applyLoopText() {
            loopText.setText("A " + (loopA >= 0 ? Fx.timeMillis(loopA) : "--") + "   B " + (loopB >= 0 ? Fx.timeMillis(loopB) : "--"));
        }

        void setTrack(Path file) {
            if (file == null || file.equals(path)) return;
            path = file;
            peaks = new float[0];
            draw();
            Fx.then(context.executors().onIo(() -> engine.computePeaks(file, 1400)), p -> {
                if (file.equals(path)) {
                    peaks = p;
                    draw();
                }
            });
        }

        void setPlayback(double position, double duration, double loopStart, double loopEnd, boolean loopActive) {
            if (position == pos && duration == length && loopStart == a && loopEnd == b && loopActive == loop) return;
            pos = position;
            length = duration;
            a = loopStart;
            b = loopEnd;
            loop = loopActive;
            draw();
        }

        private void resize() {
            canvas.setWidth(Math.max(1, getWidth() - 2));
            canvas.setHeight(Math.max(1, getHeight() - 2));
            canvas.relocate(1, 1);
            draw();
        }

        private void draw() {
            double w = canvas.getWidth(), h = canvas.getHeight(), mid = h / 2;
            var g = canvas.getGraphicsContext2D();
            g.setFill(com.bybobylab.ui.controls.Theme.BG0);
            g.fillRect(0, 0, w, h);
            if (length > 0 && a >= 0 && b > a) {
                g.setFill(loop ? javafx.scene.paint.Color.color(0.12, 0.65, 1.0, 0.20) : javafx.scene.paint.Color.color(0.6, 0.65, 0.7, 0.10));
                g.fillRect(a / length * w, 0, (b - a) / length * w, h);
            }
            int buckets = peaks.length / 2;
            if (buckets > 0) {
                double playedX = length > 0 ? pos / length * w : 0;
                for (int x = 0; x < (int) w; x++) {
                    int i = Math.min(buckets - 1, (int) ((double) x / w * buckets));
                    double lo = peaks[i * 2], hi = peaks[i * 2 + 1];
                    g.setStroke(x < playedX ? com.bybobylab.ui.controls.Theme.ACCENT : com.bybobylab.ui.controls.Theme.METAL_HI);
                    g.strokeLine(x + 0.5, mid - hi * mid * 0.92, x + 0.5, mid - lo * mid * 0.92 + 0.5);
                }
            } else {
                g.setStroke(com.bybobylab.ui.controls.Theme.LINE);
                g.strokeLine(0, mid, w, mid);
            }
            if (length > 0) {
                if (a >= 0) marker(g, a / length * w, h, loop);
                if (b > a) marker(g, b / length * w, h, loop);
                g.setStroke(com.bybobylab.ui.controls.Theme.TEXT);
                g.setLineWidth(1.5);
                double x = pos / length * w;
                g.strokeLine(x, 0, x, h);
                g.setLineWidth(1.0);
            }
        }

        private void marker(javafx.scene.canvas.GraphicsContext g, double x, double h, boolean active) {
            g.setStroke(active ? com.bybobylab.ui.controls.Theme.CYAN : com.bybobylab.ui.controls.Theme.TEXT_FAINT);
            g.strokeLine(x, 0, x, h);
        }
    }

    // ------------------------------------------------------------------ transport bar binding
    private final class PracticeTransport implements TransportController {
        final ReadOnlyBooleanWrapper playing = new ReadOnlyBooleanWrapper(), recording = new ReadOnlyBooleanWrapper();
        final ReadOnlyDoubleWrapper position = new ReadOnlyDoubleWrapper(), duration = new ReadOnlyDoubleWrapper();
        final ReadOnlyStringWrapper title = new ReadOnlyStringWrapper("Practice");

        @Override public void play() { if (!clock.music().playing()) togglePlay(); }

        @Override public void pause() { host.pause(); }

        @Override
        public void stop() {
            host.pause();
            host.seek(service.loopOn() ? service.loopStart() : 0);
            stopReview();
        }

        @Override public void previous() { host.seek(service.loopOn() ? service.loopStart() : 0); }

        @Override public void next() {}

        @Override public void toggleRecord() { toggleRecord0(); }

        @Override public void seek(double seconds) { host.seek(seconds); }

        @Override public boolean canRecord() { return true; }

        @Override public boolean canSkip() { return false; }

        @Override public ReadOnlyBooleanProperty playingProperty() { return playing.getReadOnlyProperty(); }

        @Override public ReadOnlyBooleanProperty recordingProperty() { return recording.getReadOnlyProperty(); }

        @Override public ReadOnlyDoubleProperty positionProperty() { return position.getReadOnlyProperty(); }

        @Override public ReadOnlyDoubleProperty durationProperty() { return duration.getReadOnlyProperty(); }

        @Override public ReadOnlyStringProperty titleProperty() { return title.getReadOnlyProperty(); }
    }

    private void toggleRecord0() { toggleRecord(); }
}
