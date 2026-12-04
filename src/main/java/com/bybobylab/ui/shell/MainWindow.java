package com.bybobylab.ui.shell;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.TransportController;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.animation.FadeTransition;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.SequentialTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.transform.Scale;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

/** The main window: top bar, left navigation, central workspace, right inspector, bottom transport. */
public final class MainWindow implements Shell {

    /** A registered keyboard shortcut (shown and editable in Settings > Interface). */
    public record Shortcut(String actionId, String description, KeyCombination defaultKeys, KeyCombination keys, Runnable action) {}

    private final AppContext context;
    private final Stage stage;
    private final UiClock clock;
    private final SettingsService settings;
    private final AudioDeviceService devices;

    private final BorderPane root = new BorderPane();
    // The light behind the glass: two stacked layers so that the colour scheme of one workspace can fade
    // into the next (styles/bybobylab.css, "ambient-<workspace id>").
    private final Region ambientBack = new Region(), ambientFront = new Region();
    private final StackPane stack = new StackPane(ambientBack, ambientFront, root);
    private final ScaledPane scaled = new ScaledPane(stack);
    private ParallelTransition ambientFade;
    private FadeTransition contentFade;
    private final StackPane center = new StackPane();
    private final StackPane workspaceHost = new StackPane();
    private final VBox banners = new VBox();
    private final VBox toasts = new VBox(8);
    private final VBox navRail = new VBox();
    private final VBox inspector = new VBox();
    private final StackPane inspectorBody = new StackPane();
    private final Label inspectorTitle = Controls.heading("Inspector");
    private final TopBar topBar;
    private final TransportBar transportBar;
    private final Map<String, Workspace> workspaces = new LinkedHashMap<>();
    private final Map<String, ToggleButton> navButtons = new LinkedHashMap<>();
    private final Map<String, Shortcut> shortcuts = new LinkedHashMap<>();
    private final ToggleGroup navGroup = new ToggleGroup();
    private Workspace active;
    private Runnable miniPlayerToggle;
    private Scene scene;

    public MainWindow(AppContext context, Stage stage, UiClock clock, List<Workspace> extraWorkspaces) {
        this.context = context;
        this.stage = stage;
        this.clock = clock;
        this.settings = context.settings();
        this.devices = context.devices();
        context.register(Shell.class, this);

        topBar = new TopBar(clock, devices, context.engine().isAvailable(), () -> show("settings"), () -> show("settings"));
        transportBar = new TransportBar(clock, devices);

        List<Workspace> all = new ArrayList<>(extraWorkspaces);
        for (Module m : context.modules()) all.addAll(m.createWorkspaces(context));
        all.sort(Comparator.comparingInt(Workspace::order));
        for (Workspace w : all) workspaces.put(w.id(), w);

        stack.getStyleClass().add("app-stack");
        for (Region layer : new Region[] {ambientBack, ambientFront}) {
            layer.getStyleClass().add("ambient");
            layer.setMouseTransparent(true);
            layer.setCache(true);  // a still picture: keep it as a texture instead of re-drawing the gradients
        }

        buildNavigation();
        buildInspector();

        toasts.setAlignment(Pos.BOTTOM_CENTER);
        toasts.setPadding(new Insets(0, 0, 18, 0));
        toasts.setMouseTransparent(true);
        toasts.setPickOnBounds(false);
        VBox middle = new VBox(banners, workspaceHost);
        VBox.setVgrow(workspaceHost, Priority.ALWAYS);
        center.getChildren().addAll(middle, toasts);

        root.setTop(topBar);
        root.setLeft(navRail);
        root.setCenter(center);
        root.setRight(inspector);
        root.setBottom(transportBar);

        clock.statusProperty().addListener((o, a, s) -> refreshBanners());
        clock.lastErrorProperty().addListener((o, a, s) -> refreshBanners());
        context.events().subscribe(AudioDeviceService.DevicesChanged.class, Fx.onFx(e -> refreshBanners()));
        refreshBanners();
        registerDefaultShortcuts();
    }

    /** Creates the scene, restores the window geometry and shows the start workspace. */
    public Scene createScene() {
        scene = new Scene(scaled, 1440, 900);
        Theme.apply(scene, settings.getString(SettingKeys.THEME, "dark"));
        applyScale(settings.getDouble(SettingKeys.UI_SCALE, 1.0));
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::handleShortcut);
        stage.setMinWidth(1080);
        stage.setMinHeight(680);
        String start = settings.getString(SettingKeys.STARTUP_WORKSPACE, "last");
        if ("last".equals(start)) start = settings.getString(SettingKeys.LAST_WORKSPACE, "music");
        if (!workspaces.containsKey(start)) start = workspaces.isEmpty() ? "" : workspaces.keySet().iterator().next();
        if (!start.isEmpty()) show(start);
        return scene;
    }

    public void applyTheme(String name) { if (scene != null) Theme.apply(scene, name); }

    public void applyScale(double factor) { scaled.setFactor(Math.max(0.75, Math.min(1.6, factor))); }

    public List<Workspace> workspaces() { return List.copyOf(workspaces.values()); }

    public List<Shortcut> shortcuts() { return List.copyOf(shortcuts.values()); }

    /** Changes the keys of a shortcut and stores the choice; null restores the default. */
    public void rebindShortcut(String actionId, KeyCombination keys) {
        Shortcut s = shortcuts.get(actionId);
        if (s == null) return;
        if (keys == null) settings.remove(SettingKeys.UI_SHORTCUT_PREFIX + actionId);
        else settings.put(SettingKeys.UI_SHORTCUT_PREFIX + actionId, keys.getName());
        shortcuts.put(actionId, new Shortcut(s.actionId(), s.description(), s.defaultKeys(), keys == null ? s.defaultKeys() : keys, s.action()));
    }

    // ------------------------------------------------------------------ Shell
    @Override
    public void show(String workspaceId) {
        Workspace next = workspaces.get(workspaceId);
        if (next == null || next == active) return;
        if (active != null) active.onHidden();
        active = next;
        Node content = next.content();
        workspaceHost.getChildren().setAll(content);
        fadeIn(content);
        setAmbient(workspaceId);
        topBar.setWorkspace(next.title());
        ToggleButton button = navButtons.get(workspaceId);
        if (button != null) button.setSelected(true);
        setInspector(next.inspector());
        TransportController transport = next.transport();
        transportBar.setController(transport != null ? transport : context.find(TransportController.class).orElse(null));
        settings.put(SettingKeys.LAST_WORKSPACE, workspaceId);
        next.onShown();
    }

    /** Lets the room light of the previous workspace fade into the one of the workspace that opens. */
    private void setAmbient(String workspaceId) {
        if (ambientFade != null) ambientFade.stop();
        // the light that is on now moves to the back layer and goes out while the new one comes up in front
        ambientBack.getStyleClass().setAll(ambientFront.getStyleClass());
        ambientBack.setOpacity(1);
        ambientFront.getStyleClass().setAll("ambient", "ambient-" + workspaceId);
        ambientFront.setOpacity(0);
        FadeTransition up = new FadeTransition(Duration.millis(420), ambientFront);
        up.setToValue(1);
        FadeTransition down = new FadeTransition(Duration.millis(420), ambientBack);
        down.setToValue(0);
        ambientFade = new ParallelTransition(up, down);
        ambientFade.play();
    }

    /** A workspace answers the click that opened it: it comes up quickly instead of snapping in. */
    private void fadeIn(Node content) {
        if (contentFade != null) {
            contentFade.stop();
            contentFade.getNode().setOpacity(1);
        }
        content.setOpacity(0.25);
        contentFade = new FadeTransition(Duration.millis(170), content);
        contentFade.setToValue(1);
        contentFade.play();
    }

    @Override public String activeWorkspaceId() { return active == null ? "" : active.id(); }

    @Override
    public void toast(String message, ToastKind kind) {
        Fx.run(() -> {
            Label label = new Label(message);
            label.setWrapText(true);
            label.setMaxWidth(560);
            HBox box = new HBox(label);
            box.getStyleClass().addAll("toast", kind.name().toLowerCase());
            box.setMaxWidth(HBox.USE_PREF_SIZE);
            toasts.getChildren().add(box);
            if (toasts.getChildren().size() > 4) toasts.getChildren().remove(0);
            FadeTransition in = new FadeTransition(Duration.millis(160), box);
            in.setFromValue(0);
            in.setToValue(1);
            FadeTransition out = new FadeTransition(Duration.millis(400), box);
            out.setToValue(0);
            SequentialTransition seq = new SequentialTransition(in, new PauseTransition(Duration.seconds(kind == ToastKind.ERROR ? 6.5 : 3.5)), out);
            seq.setOnFinished(e -> toasts.getChildren().remove(box));
            seq.play();
        });
    }

    @Override public Window window() { return stage; }

    @Override
    public void setInspector(Node content) {
        boolean wanted = settings.getBoolean(SettingKeys.UI_SHOW_INSPECTOR, true);
        if (content == null) inspectorBody.getChildren().clear();
        else inspectorBody.getChildren().setAll(content);
        Fx.setShown(inspector, content != null && wanted);
    }

    @Override
    public void registerShortcut(String actionId, String description, KeyCombination defaultKeys, Runnable action) {
        KeyCombination keys = defaultKeys;
        String override = settings.getString(SettingKeys.UI_SHORTCUT_PREFIX + actionId, "");
        if (!override.isEmpty()) {
            try {
                keys = KeyCombination.valueOf(override);
            } catch (RuntimeException ignored) {
                keys = defaultKeys;
            }
        }
        shortcuts.put(actionId, new Shortcut(actionId, description, defaultKeys, keys, action));
    }

    @Override public void setMiniPlayerProvider(Runnable toggleMiniPlayer) { this.miniPlayerToggle = toggleMiniPlayer; }

    // ------------------------------------------------------------------ construction
    private void buildNavigation() {
        navRail.getStyleClass().add("nav-rail");
        boolean collapsed = settings.getBoolean(SettingKeys.UI_NAV_COLLAPSED, false);
        for (Workspace w : workspaces.values()) {
            ToggleButton b = new ToggleButton(w.title());
            b.setGraphic(Icons.of(w.iconPath(), 18));
            b.getStyleClass().setAll("nav-button");
            b.setToggleGroup(navGroup);
            b.setFocusTraversable(false);
            b.setTooltip(new Tooltip(w.title()));
            b.setOnAction(e -> {
                b.setSelected(true);  // a navigation entry cannot be switched off, only replaced
                show(w.id());
            });
            if ("settings".equals(w.id())) navRail.getChildren().add(Controls.spacer());
            navRail.getChildren().add(b);
            navButtons.put(w.id(), b);
        }
        Button collapse = Controls.iconButton(Icons.MENU, "Collapse / expand the navigation");
        collapse.setOnAction(e -> setNavCollapsed(!navRail.getStyleClass().contains("collapsed")));
        navRail.getChildren().add(0, collapse);
        setNavCollapsed(collapsed);
    }

    private void setNavCollapsed(boolean collapsed) {
        navRail.getStyleClass().remove("collapsed");
        if (collapsed) navRail.getStyleClass().add("collapsed");
        for (Map.Entry<String, ToggleButton> e : navButtons.entrySet()) e.getValue().setText(collapsed ? "" : workspaces.get(e.getKey()).title());
        settings.put(SettingKeys.UI_NAV_COLLAPSED, collapsed);
    }

    private void buildInspector() {
        inspector.getStyleClass().add("inspector");
        Button hide = Controls.iconButton(Icons.CHEVRON_RIGHT, "Hide the inspector (Ctrl+I)", 14);
        hide.setOnAction(e -> toggleInspector());
        HBox header = new HBox(inspectorTitle, Controls.spacer(), hide);
        header.getStyleClass().add("inspector-header");
        ScrollPane scroll = new ScrollPane(inspectorBody);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        inspectorBody.getStyleClass().add("inspector-body");
        inspectorBody.setAlignment(Pos.TOP_LEFT);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        inspector.getChildren().addAll(header, scroll);
    }

    private void toggleInspector() {
        boolean show = !settings.getBoolean(SettingKeys.UI_SHOW_INSPECTOR, true);
        settings.put(SettingKeys.UI_SHOW_INSPECTOR, show);
        Fx.setShown(inspector, show && !inspectorBody.getChildren().isEmpty());
        if (!show) toast("Inspector hidden - press Ctrl+I to show it again", ToastKind.INFO);
    }

    // ------------------------------------------------------------------ device banners
    private void refreshBanners() {
        banners.getChildren().clear();
        if (!context.engine().isAvailable()) {
            banners.getChildren().add(banner("danger", Icons.WARNING,
                    "The audio engine is not available: " + context.engine().unavailableReason() + " Playback, guitar processing and recording are disabled."));
            return;
        }
        AudioStatus s = clock.statusProperty().get();
        String error = clock.lastErrorProperty().get();
        boolean configured = devices.isConfigured();
        String wanted = !devices.wantedInputName().isEmpty() ? devices.wantedInputName() : devices.wantedOutputName();
        if (wanted.isEmpty()) wanted = "The configured audio device";

        if (configured && (!s.running() || devices.fallbackActive())) {
            Button retry = new Button("Retry");
            retry.setOnAction(e -> Fx.then(devices.retry(), r -> {
                if (!r.ok()) toast(r.error(), ToastKind.ERROR);
            }));
            Button setup = new Button("Audio Settings");
            setup.setOnAction(e -> show("settings"));
            if (devices.fallbackActive()) {
                banners.getChildren().add(banner("info", Icons.INFO,
                        wanted + " is not available. Music is playing through the default output; guitar input is off. Byboby-lab switches back automatically when the device returns.",
                        retry, setup));
            } else {
                Button fallback = new Button("Use default output for music");
                fallback.setOnAction(e -> devices.useDefaultOutputForNow());
                String detail = s.lost() ? "The device was disconnected." : (error == null || error.isEmpty() ? "It could not be opened." : error);
                banners.getChildren().add(banner("danger", Icons.WARNING,
                        wanted + " is not available. " + detail + " No other device has been substituted.", retry, fallback, setup));
            }
        } else if (!configured) {
            boolean swissonic = AudioDeviceService.anySwissonic(devices.devices());
            Button setup = Controls.primaryButton("Set up audio interface", null);
            setup.setOnAction(e -> show("settings"));
            banners.getChildren().add(banner("info", Icons.INFO,
                    (swissonic ? "A Swissonic interface was detected. " : "") + "No audio interface has been selected yet"
                            + (s.running() ? " - music plays through the default output." : ".") + " Select your interface to play and record guitar.",
                    setup));
        }
    }

    private Node banner(String kind, String icon, String message, Node... actions) {
        Label text = new Label(message);
        text.setWrapText(true);
        HBox.setHgrow(text, Priority.ALWAYS);
        text.setMaxWidth(Double.MAX_VALUE);
        HBox box = new HBox(Icons.of(icon, 16), text);
        box.getChildren().addAll(actions);
        // the message shortens in a narrow window, the action keeps its whole label
        for (Node action : actions) {
            if (action instanceof Region r) r.setMinWidth(Region.USE_PREF_SIZE);
        }
        box.getStyleClass().addAll("banner", kind);
        return box;
    }

    // ------------------------------------------------------------------ shortcuts
    private void registerDefaultShortcuts() {
        registerShortcut("transport.playPause", "Play / pause", new KeyCodeCombination(KeyCode.SPACE), transportBar::togglePlay);
        registerShortcut("transport.stop", "Stop", new KeyCodeCombination(KeyCode.PERIOD, KeyCombination.CONTROL_DOWN), () -> {
            if (transportBar.controller() != null) transportBar.controller().stop();
        });
        registerShortcut("transport.next", "Next track", new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.CONTROL_DOWN), () -> {
            if (transportBar.controller() != null) transportBar.controller().next();
        });
        registerShortcut("transport.previous", "Previous track", new KeyCodeCombination(KeyCode.LEFT, KeyCombination.CONTROL_DOWN), () -> {
            if (transportBar.controller() != null) transportBar.controller().previous();
        });
        registerShortcut("transport.record", "Record", new KeyCodeCombination(KeyCode.R, KeyCombination.CONTROL_DOWN), () -> {
            TransportController c = transportBar.controller();
            if (c != null && c.canRecord()) c.toggleRecord();
        });
        int index = 1;
        for (Workspace w : workspaces.values()) {
            if (index > 9) break;
            KeyCode digit = KeyCode.getKeyCode(Integer.toString(index));
            String id = w.id();
            registerShortcut("workspace." + id, "Open " + w.title(), new KeyCodeCombination(digit, KeyCombination.CONTROL_DOWN), () -> show(id));
            index++;
        }
        registerShortcut("view.inspector", "Show / hide the inspector", new KeyCodeCombination(KeyCode.I, KeyCombination.CONTROL_DOWN), this::toggleInspector);
        registerShortcut("view.miniPlayer", "Mini-player", new KeyCodeCombination(KeyCode.M, KeyCombination.CONTROL_DOWN), () -> {
            if (miniPlayerToggle != null) miniPlayerToggle.run();
        });
        registerShortcut("view.fullScreen", "Full screen", new KeyCodeCombination(KeyCode.F11), () -> stage.setFullScreen(!stage.isFullScreen()));
    }

    /*
     * Shortcut scope. An action id that starts with a workspace id ("guitar.undo", "recording.split")
     * belongs to that workspace and only fires while it is showing, so different workspaces can use the
     * same keys. Everything else ("transport.", "view.", "workspace.", "music.") is global. The PRESETS
     * and PROJECTS screens share the shortcuts of the module that provides them.
     */
    private static final java.util.Set<KeyCode> EDITING_KEYS =
            java.util.Set.of(KeyCode.Z, KeyCode.Y, KeyCode.A, KeyCode.C, KeyCode.V, KeyCode.X, KeyCode.LEFT, KeyCode.RIGHT, KeyCode.BACK_SPACE, KeyCode.DELETE);

    private boolean isGlobal(Shortcut s) {
        int dot = s.actionId().indexOf('.');
        String scope = dot > 0 ? s.actionId().substring(0, dot) : "";
        // the music player runs in every workspace, so its shortcuts (volume, seek, favourite) do too
        return "music".equals(scope) || !workspaces.containsKey(scope);
    }

    private boolean belongsToActiveWorkspace(Shortcut s) {
        int dot = s.actionId().indexOf('.');
        String scope = dot > 0 ? s.actionId().substring(0, dot) : "", activeId = activeWorkspaceId();
        return scope.equals(activeId) || ("guitar".equals(scope) && "presets".equals(activeId)) || ("recording".equals(scope) && "projects".equals(activeId));
    }

    private void handleShortcut(KeyEvent event) {
        boolean typing = scene.getFocusOwner() instanceof TextInputControl;
        // the active workspace's own binding wins over a global one on the same keys
        List<Shortcut> candidates = new ArrayList<>();
        for (Shortcut s : shortcuts.values()) if (belongsToActiveWorkspace(s)) candidates.add(s);
        for (Shortcut s : shortcuts.values()) if (!belongsToActiveWorkspace(s) && isGlobal(s)) candidates.add(s);
        for (Shortcut s : candidates) {
            if (!s.keys().match(event)) continue;
            // plain keys (Space, letters) must stay usable inside text fields
            if (typing && !event.isControlDown() && !event.isAltDown() && !event.getCode().isFunctionKey()) return;
            // ...and so must the editing keys of the text field itself (undo, redo, select all, clipboard)
            if (typing && event.isControlDown() && !event.isAltDown() && EDITING_KEYS.contains(event.getCode())) return;
            s.action().run();
            event.consume();
            return;
        }
    }

    // ------------------------------------------------------------------ interface scaling
    /** Lays its child out at (size / factor) and scales it up, so the whole interface zooms uniformly. */
    private static final class ScaledPane extends Pane {
        private final Node child;
        private final Scale scale = new Scale(1, 1, 0, 0);
        private double factor = 1.0;

        ScaledPane(Node child) {
            this.child = child;
            child.getTransforms().add(scale);
            getChildren().add(child);
        }

        void setFactor(double f) {
            factor = f;
            scale.setX(f);
            scale.setY(f);
            requestLayout();
        }

        @Override
        protected void layoutChildren() { child.resizeRelocate(0, 0, getWidth() / factor, getHeight() / factor); }
    }
}
