package com.bybobylab.ui.guitar;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.guitar.RigService;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.shell.MainWindow;
import com.bybobylab.ui.tuner.TunerPanel;

import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * GUITAR: the live rig. From top to bottom - preset bar, guitar input strip, the pedalboard with the
 * whole signal path, and the amplifier and cabinet panels; the inspector on the right explains the
 * selected block. Every control edits the {@link RigService}, which drives the audio engine.
 */
public final class GuitarWorkspace implements Workspace {
    /** Below this content width the cabinet panel moves under the amplifier panel. */
    private static final double SIDE_BY_SIDE_WIDTH = 930;

    private final AppContext context;
    private final RigService rig;
    private final PresetService presets;
    private final ObjectProperty<String> selection = new SimpleObjectProperty<>();
    private StackPane root;
    private PedalboardView board;
    private PedalBrowser browser;
    private RigInspector inspector;
    private TunerOverlay tuner;

    public GuitarWorkspace(AppContext context) {
        this.context = context;
        this.rig = context.get(RigService.class);
        this.presets = context.get(PresetService.class);
    }

    @Override public String id() { return "guitar"; }

    @Override public String title() { return "GUITAR"; }

    @Override public String iconPath() { return Icons.GUITAR; }

    @Override public int order() { return 200; }

    @Override
    public Node content() {
        if (root != null) return root;
        Shell shell = context.get(Shell.class);
        UiClock clock = context.get(UiClock.class);
        EngineDescription d = context.engine().description();

        browser = new PedalBrowser(d, context.find(com.bybobylab.guitar.PluginLibrary.class).orElse(null), context.executors().io(),
                context.find(com.bybobylab.guitar.PluginGuard.class).orElse(null));
        board = new PedalboardView(rig, clock, selection, browser, message -> shell.toast(message, Shell.ToastKind.WARNING));
        AmpPanel amp = new AmpPanel(rig, clock, selection);
        CabinetPanel cabinet = new CabinetPanel(rig, selection, new CabinetPanel.Services(shell::window, presets.impulseResponses(), context.engine(),
                context.executors().io(), (message, error) -> shell.toast(message, error ? Shell.ToastKind.ERROR : Shell.ToastKind.SUCCESS), rig::cabinetProblem));
        PresetBar bar = new PresetBar(rig, presets, shell, () -> shell.show("presets"));
        InputPanel input = new InputPanel(context.devices(), context.engine(), clock, context.settings(), () -> shell.show("settings"));

        StackPane ampAndCab = new StackPane();
        VBox page = new VBox(7, bar, input, board, ampAndCab);
        page.getStyleClass().add("guitar-page");
        VBox.setVgrow(board, Priority.ALWAYS);
        Runnable arrange = () -> {
            boolean wide = page.getWidth() <= 0 || page.getWidth() >= SIDE_BY_SIDE_WIDTH;
            boolean isWide = !ampAndCab.getChildren().isEmpty() && ampAndCab.getChildren().get(0) instanceof HBox;
            if (!ampAndCab.getChildren().isEmpty() && wide == isWide) return;
            if (amp.getParent() instanceof Pane old) old.getChildren().clear();
            if (wide) {
                HBox.setHgrow(amp, Priority.ALWAYS);
                cabinet.setMinWidth(410);
                cabinet.setPrefWidth(430);
                ampAndCab.getChildren().setAll(new HBox(8, amp, cabinet));
            } else {
                cabinet.setPrefWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
                ampAndCab.getChildren().setAll(new VBox(8, amp, cabinet));
            }
        };
        page.widthProperty().addListener((o, was, is) -> arrange.run());
        arrange.run();

        ScrollPane scroll = new ScrollPane(page);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        // The page narrows as far as its controls allow. Below that - a small window with the inspector open -
        // it scrolls sideways, so that nothing is cut off out of reach.
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        tuner = new TunerOverlay(TunerPanel.forContext(context, false), shown -> input.setTunerShown(shown));
        input.setOnTuner(show -> {
            if (show) tuner.open();
            else tuner.close();
        });
        root = new StackPane(scroll, browser, tuner);
        root.getStyleClass().addAll("workspace", "guitar-workspace");

        rig.addNoticeListener(message -> shell.toast(message, Shell.ToastKind.WARNING));
        return root;
    }

    @Override
    public Node inspector() {
        if (inspector == null) inspector = new RigInspector(rig, selection, this::shortcutList);
        return inspector;
    }

    @Override
    public void onHidden() {
        if (browser != null) browser.close();
        if (tuner != null) tuner.close();
    }

    /** Switches the selected pedal on or off (keyboard shortcut). Returns false when no pedal is selected. */
    public boolean toggleSelectedPedal() {
        String id = selection.get();
        RigModel.Pedal pedal = id == null ? null : rig.current().pedals.stream().filter(p -> p.id.equals(id)).findFirst().orElse(null);
        if (pedal == null) return false;
        rig.setPedalEnabled(id, !pedal.enabled);
        return true;
    }

    /** The guitar shortcuts with the keys they are bound to right now, for the inspector. */
    private List<String[]> shortcutList() {
        List<String[]> list = new ArrayList<>();
        context.find(MainWindow.class).ifPresent(window -> {
            for (MainWindow.Shortcut s : window.shortcuts()) {
                if (!s.actionId().startsWith("guitar.")) continue;
                String what = s.description().replace("Guitar: ", "");
                list.add(new String[] {s.keys().getDisplayText(), what.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + what.substring(1)});
            }
        });
        return list;
    }

    // ------------------------------------------------------------------ verification screenshots
    @Override
    public List<String> screenshotStates() { return List.of("pedal-selected", "add-pedal", "eq-and-wah", "impulse-response", "amp-selected", "tuner"); }

    @Override
    public void showScreenshotState(String state) {
        content();
        browser.close();
        tuner.close();
        EngineDescription d = context.engine().description();
        switch (state) {
            case "pedal-selected" -> rig.current().pedals.stream().filter(p -> !p.post).reduce((a, b) -> b).ifPresent(p -> selection.set(p.id));
            case "add-pedal" -> board.openBrowser(PedalBrowser.Placement.AUTO);
            case "eq-and-wah" -> {
                RigModel check = RigModel.defaultRig(d);
                for (String type : List.of("wah", "parametriceq", "pitchshifter", "tremolo", "delay")) {
                    if (d.effect(type).isPresent()) check.pedals.add(RigModel.newPedal(d, type));
                }
                check.amp.model = d.amp().models().get(Math.min(1, d.amp().models().size() - 1)).id();
                rig.load(check, "Wah and EQ layout");
                rig.current().pedals.stream().findFirst().ifPresent(p -> selection.set(p.id));
            }
            case "impulse-response" -> {
                presets.userPresets().stream().filter(p -> !p.rig().cab.irPath.isEmpty()).findFirst().map(Preset::id).ifPresent(rig::loadPreset);
                selection.set(PedalboardView.CABINET);
            }
            case "tuner" -> {
                rig.loadPreset(Preset.BUILT_IN_PREFIX + "sad-but-true-rhythm");  // a preset that asks for another tuning
                tuner.open();
            }
            case "amp-selected" -> {
                rig.loadPreset(Preset.BUILT_IN_PREFIX + "modern-metal");
                selection.set(PedalboardView.AMP);
                Platform.runLater(board::scrollToEnd);
            }
            default -> { }
        }
    }
}
