package com.bybobylab.ui.settings;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.AppPaths;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.shell.MainWindow;
import java.awt.Desktop;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** SETTINGS: General, Audio, Playback, Recording, Interface, About. Every control writes through immediately. */
public final class SettingsWorkspace implements Workspace {
    private final AppContext context;
    private final SettingsService settings;
    private MainWindow window;
    private VBox root;
    private TabPane tabs;

    public SettingsWorkspace(AppContext context) {
        this.context = context;
        this.settings = context.settings();
    }

    /** The window is needed for theme / scale changes and the shortcut list; set right after construction. */
    public void attach(MainWindow window) { this.window = window; }

    @Override public String id() { return "settings"; }

    @Override public String title() { return "SETTINGS"; }

    @Override public String iconPath() { return Icons.SETTINGS; }

    @Override public int order() { return 900; }

    @Override public java.util.List<String> screenshotStates() { return java.util.List.of("general", "playback", "recording", "interface", "about"); }

    @Override
    public void showScreenshotState(String state) {
        content();
        for (Tab t : tabs.getTabs()) if (t.getText().equalsIgnoreCase(state)) tabs.getSelectionModel().select(t);
    }

    @Override
    public Node content() {
        if (root == null) {
            tabs = new TabPane(tab("Audio", new AudioSetupPane(context)), tab("General", general()), tab("Playback", playback()),
                    tab("Recording", recording()), tab("Interface", interfacePage()), tab("About", about()));
            tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
            VBox.setVgrow(tabs, Priority.ALWAYS);
            root = new VBox(10, Controls.title("Settings"), tabs);
            root.getStyleClass().add("workspace");
        }
        return root;
    }

    private static Tab tab(String title, Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab(title, scroll);
    }

    // ------------------------------------------------------------------ pages
    private Node general() {
        Map<String, String> themes = new LinkedHashMap<>();
        themes.put("dark", "Stage Glass (coloured light)");
        themes.put("graphite", "Graphite Glass (white light)");
        ComboBox<String> theme = combo(SettingKeys.THEME, themes, "dark");
        theme.valueProperty().addListener((o, a, b) -> { if (window != null) window.applyTheme(settings.getString(SettingKeys.THEME, "dark")); });

        Map<String, String> starts = new LinkedHashMap<>();
        starts.put("last", "Last used workspace");
        if (window != null) for (Workspace w : window.workspaces()) starts.put(w.id(), capitalise(w.title()));
        return page(Controls.panel("Appearance and startup", Controls.formRow("Theme", theme),
                        Controls.caption("The stylesheet changes immediately; knobs, meters and waveforms pick up the new palette after a restart."),
                        Controls.formRow("Open at startup", combo(SettingKeys.STARTUP_WORKSPACE, starts, "last")),
                        Controls.formRow("", check(SettingKeys.RESTORE_SESSION, "Reopen the last project and play queue", true))),
                Controls.panel("Folders", Controls.formRow("Default music folder", folder(SettingKeys.MUSIC_FOLDER, AppPaths.defaultMusicDir())),
                        Controls.formRow("Default project folder", folder(SettingKeys.PROJECTS_FOLDER, AppPaths.defaultProjectsDir())),
                        Controls.caption("New recording projects are created in the project folder. Each project is a folder with project.json, audio, exports, presets and backups.")));
    }

    private Node playback() {
        Slider volume = new Slider(0, 1, settings.getDouble(SettingKeys.PLAYBACK_VOLUME, 0.8));
        volume.setMaxWidth(260);
        volume.valueProperty().addListener((o, a, v) -> settings.put(SettingKeys.PLAYBACK_VOLUME, v.doubleValue()));
        Map<String, String> repeat = new LinkedHashMap<>();
        repeat.put("off", "Off");
        repeat.put("all", "Repeat all");
        repeat.put("one", "Repeat one");
        return page(Controls.panel("Playback preferences", Controls.formRow("Default volume", volume),
                Controls.formRow("Repeat", combo(SettingKeys.PLAYBACK_REPEAT, repeat, "off")),
                Controls.formRow("", check(SettingKeys.PLAYBACK_SHUFFLE, "Shuffle", false)),
                Controls.formRow("", check(SettingKeys.PLAYBACK_GAPLESS, "Gapless playback (the next track is prepared before the current one ends)", true)),
                Controls.formRow("", check(SettingKeys.PLAYBACK_RESUME, "Restore the queue and position when Byboby-lab starts", true)),
                Controls.caption("Changes apply to the player immediately. The equalizer and its presets are in the MUSIC workspace.")));
    }

    private Node recording() {
        Map<String, String> depth = new LinkedHashMap<>();
        depth.put("16", "16-bit PCM");
        depth.put("24", "24-bit PCM (recommended)");
        depth.put("32", "32-bit float");
        Map<String, String> kbps = new LinkedHashMap<>();
        for (int k : new int[] {128, 160, 192, 256, 320}) kbps.put(Integer.toString(k), k + " kbps");
        return page(Controls.panel("Recording format", Controls.formRow("Format", new Label("WAV (uncompressed)")),
                        Controls.formRow("Bit depth", combo(SettingKeys.RECORDING_BIT_DEPTH, depth, "24")),
                        Controls.formRow("Sample rate", new Label("Follows the audio device (Audio tab)")),
                        Controls.formRow("", check(SettingKeys.RECORDING_RECORD_DI, "Also record the dry guitar signal (DI) for re-amping", true)),
                        Controls.formRow("MP3 export quality", combo(SettingKeys.EXPORT_MP3_KBPS, kbps, "192"))),
                Controls.panel("Locations", Controls.formRow("Practice takes", folder(SettingKeys.PRACTICE_FOLDER, AppPaths.defaultPracticeDir())),
                        Controls.caption("Project recordings are stored inside each project's audio folder.")),
                Controls.panel("Count-in and metronome", Controls.formRow("Count-in", spinner(SettingKeys.RECORDING_COUNT_IN_BARS, 0, 4, 1, " bar(s)")),
                        Controls.formRow("Tempo", spinner(SettingKeys.RECORDING_TEMPO, 30, 300, 120, " BPM")),
                        Controls.formRow("Beats per bar", spinner(SettingKeys.RECORDING_BEATS_PER_BAR, 1, 12, 4, "")),
                        Controls.formRow("", check(SettingKeys.RECORDING_METRONOME, "Metronome while recording", false)),
                        Controls.formRow("Metronome level", spinner(SettingKeys.RECORDING_METRONOME_DB, -30, 6, -8, " dB"))),
                Controls.panel("Latency compensation",
                        Controls.formRow("Extra offset", spinner(SettingKeys.RECORDING_LATENCY_OFFSET_MS, -50, 100, 0, " ms")),
                        Controls.caption("Takes are shifted earlier by the round-trip latency so they line up with what you played to: the loopback-measured value "
                                + "when one exists (Audio tab), otherwise the figure reported by the driver. Use the extra offset to fine-tune by ear.")));
    }

    private Node interfacePage() {
        Slider scale = new Slider(0.8, 1.5, settings.getDouble(SettingKeys.UI_SCALE, 1.0));
        scale.setMajorTickUnit(0.1);
        scale.setMinorTickCount(0);
        scale.setSnapToTicks(true);
        scale.setShowTickMarks(true);
        scale.setMaxWidth(260);
        Label scaleText = Controls.readout(String.format(Locale.ROOT, "%d%%", Math.round(scale.getValue() * 100)));
        scale.valueProperty().addListener((o, a, v) -> scaleText.setText(String.format(Locale.ROOT, "%d%%", Math.round(v.doubleValue() * 100))));
        scale.valueChangingProperty().addListener((o, was, changing) -> { if (!changing) applyScale(scale.getValue()); });
        scale.setOnMouseReleased(e -> applyScale(scale.getValue()));

        Map<String, String> vis = new LinkedHashMap<>();
        vis.put("bars", "Spectrum bars");
        vis.put("line", "Spectrum line");
        vis.put("off", "Off");
        CheckBox inspector = check(SettingKeys.UI_SHOW_INSPECTOR, "Show the inspector panel on the right", true);

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(6);
        if (window != null) {
            int row = 0;
            for (MainWindow.Shortcut s : window.shortcuts()) {
                Label description = new Label(s.description());
                TextField keys = new TextField(s.keys().getDisplayText());
                keys.setEditable(false);
                keys.setPrefWidth(170);
                keys.setPromptText("Press keys...");
                keys.setOnKeyPressed(e -> {
                    KeyCode code = e.getCode();
                    if (code.isModifierKey() || code == KeyCode.TAB) return;
                    if (code == KeyCode.ESCAPE) {
                        keys.getParent().requestFocus();
                        return;
                    }
                    // exactly the modifiers that are held, nothing implied
                    KeyCombination strict = strict(code, e.isShiftDown(), e.isControlDown(), e.isAltDown());
                    window.rebindShortcut(s.actionId(), strict);
                    keys.setText(strict.getDisplayText());
                    e.consume();
                });
                Button reset = Controls.iconButton(Icons.REFRESH, "Restore the default (" + s.defaultKeys().getDisplayText() + ")", 13);
                reset.setOnAction(e -> {
                    window.rebindShortcut(s.actionId(), null);
                    keys.setText(s.defaultKeys().getDisplayText());
                });
                grid.addRow(row++, description, keys, reset);
            }
        }
        return page(Controls.panel("Display", Controls.formRow("Interface scale", Controls.row(10, scale, scaleText)),
                        Controls.formRow("Visualizer", combo(SettingKeys.UI_VISUALIZER, vis, "bars")), Controls.formRow("Panels", inspector)),
                Controls.panel("Keyboard shortcuts", Controls.caption("Click a field and press the new key combination. Plain keys do not fire while you type in a text field."), grid));
    }

    private static KeyCombination strict(KeyCode code, boolean shift, boolean control, boolean alt) {
        java.util.List<KeyCombination.Modifier> mods = new java.util.ArrayList<>();
        if (shift) mods.add(KeyCombination.SHIFT_DOWN);
        if (control) mods.add(KeyCombination.CONTROL_DOWN);
        if (alt) mods.add(KeyCombination.ALT_DOWN);
        return new KeyCodeCombination(code, mods.toArray(new KeyCombination.Modifier[0]));
    }

    private void applyScale(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        settings.put(SettingKeys.UI_SCALE, rounded);
        if (window != null) window.applyScale(rounded);
    }

    private Node about() {
        EngineDescription d = context.engine().description();
        Path lib = NativeLibrary.loadedFrom();
        Button data = Controls.button("Open data folder", Icons.FOLDER_OPEN);
        data.setOnAction(e -> open(context.paths().home()));
        Button logs = Controls.button("Open log folder", Icons.FOLDER_OPEN);
        logs.setOnAction(e -> open(context.paths().logs()));
        return page(Controls.panel("Byboby-lab", Controls.title("Byboby-lab 1.0.0"),
                        Controls.caption("Guitar effects processor, virtual amplifiers, recording studio and music player."),
                        Controls.formRow("Audio engine", new Label(context.engine().isAvailable() ? "Native engine " + d.version() + (d.asioCompiled() ? "  (ASIO, WASAPI, DirectSound)" : "  (WASAPI, DirectSound - built without ASIO)")
                                : "Not available: " + context.engine().unavailableReason())),
                        Controls.formRow("Engine library", new Label(lib == null ? "-" : lib.toString())),
                        Controls.formRow("Processing", new Label(d.effects().size() + " effects, " + d.amp().models().size() + " amplifier models, " + d.cabinet().models().size() + " cabinets")),
                        Controls.formRow("Java", new Label(System.getProperty("java.vm.name") + " " + System.getProperty("java.version"))),
                        Controls.formRow("Data folder", new Label(context.paths().home().toString())), Controls.row(8, data, logs)),
                Controls.panel("Third-party components", Controls.caption("JavaFX (GPLv2 + Classpath exception), SQLite JDBC (Apache 2.0), Jackson (Apache 2.0), "
                        + "jaudiotagger (LGPL), miniaudio (public domain / MIT-0), stb_vorbis (public domain / MIT), nlohmann/json (MIT). "
                        + "ASIO is a trademark and software of Steinberg Media Technologies GmbH; the ASIO backend is built against the Steinberg ASIO SDK (GPLv3 option).")));
    }

    // ------------------------------------------------------------------ helpers
    private static VBox page(Node... sections) {
        VBox box = new VBox(sections);
        box.getStyleClass().add("settings-page");
        box.setMaxWidth(900);
        return box;
    }

    private static String capitalise(String upper) { return upper.isEmpty() ? upper : upper.charAt(0) + upper.substring(1).toLowerCase(Locale.ROOT); }

    private CheckBox check(String key, String label, boolean fallback) {
        CheckBox box = new CheckBox(label);
        box.setSelected(settings.getBoolean(key, fallback));
        box.selectedProperty().addListener((o, a, on) -> settings.put(key, on));
        return box;
    }

    /** Combo box storing the map key and showing the map value. */
    private ComboBox<String> combo(String key, Map<String, String> options, String fallback) {
        ComboBox<String> combo = new ComboBox<>();
        combo.getItems().addAll(options.values());
        String current = settings.getString(key, fallback);
        combo.setValue(options.getOrDefault(current, options.get(fallback)));
        combo.setPrefWidth(260);
        combo.valueProperty().addListener((o, a, shown) -> options.forEach((k, v) -> { if (v.equals(shown)) settings.put(key, k); }));
        return combo;
    }

    private Node spinner(String key, int min, int max, int fallback, String suffix) {
        Spinner<Integer> spinner = new Spinner<>(min, max, Math.max(min, Math.min(max, (int) Math.round(settings.getDouble(key, fallback)))));
        spinner.setEditable(true);
        spinner.setPrefWidth(110);
        spinner.valueProperty().addListener((o, a, v) -> { if (v != null) settings.put(key, v.intValue()); });
        HBox row = new HBox(8, spinner, new Label(suffix));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private Node folder(String key, Path fallback) {
        TextField field = new TextField(settings.getString(key, fallback.toString()));
        field.setEditable(false);
        field.setPrefWidth(420);
        Button browse = Controls.button("Browse...", Icons.FOLDER_OPEN);
        browse.setOnAction(e -> Dialogs.chooseDirectory(context.get(Shell.class).window(), "Choose folder", Path.of(field.getText())).ifPresent(p -> {
            field.setText(p.toString());
            settings.put(key, p.toString());
        }));
        HBox row = new HBox(8, field, browse);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private void open(Path folder) {
        context.executors().io().execute(() -> {
            try {
                Desktop.getDesktop().open(folder.toFile());
            } catch (Exception e) {
                context.get(Shell.class).error("Could not open " + folder);
            }
        });
    }
}
