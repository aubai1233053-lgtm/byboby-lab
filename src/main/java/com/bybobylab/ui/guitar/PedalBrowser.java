package com.bybobylab.ui.guitar;

import com.bybobylab.audio.AudioTypes.PluginInfo;
import com.bybobylab.audio.AudioTypes.PluginScan;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.effects.EffectCatalog;
import com.bybobylab.guitar.PluginGuard;
import com.bybobylab.guitar.PluginLibrary;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The "add a pedal" browser: every effect the engine offers, grouped by category, each with its colour
 * and summary. It is an overlay inside the view that hosts the pedalboard (not a separate window), so it
 * works the same in the GUITAR workspace and in the rig editor dialog.
 */
final class PedalBrowser extends StackPane {
    /** Where the chosen pedal goes. */
    enum Placement {
        /** Where that kind of effect usually sits: time-based effects after the amplifier, the rest in front. */
        AUTO,
        BEFORE_AMP,
        AFTER_CAB
    }

    /** Receives a plugin the user picked. */
    interface PluginChoice {
        /** @param replaceAmpAndCab true when Byboby-lab's own amplifier and cabinet should be switched off (amp simulators) */
        void chosen(PluginInfo plugin, Placement placement, boolean replaceAmpAndCab);
    }

    private final ToggleGroup placementGroup = new ToggleGroup();
    private final ToggleButton auto = choice("Usual place", Placement.AUTO, "Delay and reverb after the amplifier, everything else in front of it");
    private final ToggleButton before = choice("Before the amp", Placement.BEFORE_AMP, "The pedal goes in front of the amplifier");
    private final ToggleButton after = choice("After the cab", Placement.AFTER_CAB, "The pedal goes after amplifier and cabinet");
    private BiConsumer<EffectDesc, Placement> onChoose;
    private PluginChoice onPlugin;

    // ---- the plugin section (only when a plugin library is given and the rig can run plugins)
    private final PluginLibrary plugins;
    private final Executor io;
    private final VBox pluginSection = new VBox(6);
    private final FlowPane pluginCards = new FlowPane(8, 8);
    private final Label pluginStatus = Controls.caption("");
    private final Button scan = Controls.button("Scan for plugins", Icons.REFRESH);
    private final CheckBox replaceAmp = new CheckBox("Amp simulators replace the built-in amp and cabinet");
    private boolean scanning;

    private final PluginGuard guard;

    PedalBrowser(EngineDescription description) { this(description, null, null, null); }

    /**
     * @param plugins the installed VST3 plugins, or null for a browser without them (rigs that are not live)
     * @param io      runs a plugin scan
     * @param guard   knows the plugins that crashed Byboby-lab (shown as switched off); may be null
     */
    PedalBrowser(EngineDescription description, PluginLibrary plugins, Executor io, PluginGuard guard) {
        this.plugins = plugins;
        this.io = io;
        this.guard = guard;
        getStyleClass().add("pedal-browser");
        Fx.setShown(this, false);

        Region backdrop = new Region();
        backdrop.getStyleClass().add("browser-backdrop");
        backdrop.setOnMouseClicked(e -> close());

        Label title = Controls.title("Add a pedal");
        Button closeButton = Controls.iconButton(Icons.CLOSE, "Close (Esc)");
        closeButton.setOnAction(e -> close());
        HBox placement = new HBox(auto, before, after);
        placement.getStyleClass().add("segmented");
        Label where = Controls.heading("Place it");
        HBox header = new HBox(12, title, Controls.spacer(), where, placement, closeButton);
        header.setAlignment(Pos.CENTER_LEFT);

        VBox groups = new VBox(12);
        if (plugins != null) {
            buildPluginSection();
            groups.getChildren().add(pluginSection);
        }
        for (Map.Entry<String, List<EffectDesc>> group : EffectCatalog.byCategory(description).entrySet()) {
            Label heading = Controls.heading(group.getKey());
            heading.getStyleClass().add("browser-category");
            Label hint = Controls.caption(EffectCatalog.categoryHint(group.getKey()));
            HBox head = new HBox(10, heading, hint);
            head.setAlignment(Pos.BASELINE_LEFT);
            FlowPane cards = new FlowPane(8, 8);
            for (EffectDesc effect : group.getValue()) cards.getChildren().add(card(effect));
            groups.getChildren().add(new VBox(6, head, cards));
        }
        ScrollPane scroll = new ScrollPane(groups);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox panel = new VBox(12, header, scroll);
        panel.getStyleClass().addAll("panel", "browser-panel");
        panel.setMaxSize(780, 560);
        getChildren().addAll(backdrop, panel);
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
                e.consume();
            }
        });
    }

    /** Shows the browser; {@code onChoose} receives the effect the user picks and where it should go. */
    void open(Placement placement, BiConsumer<EffectDesc, Placement> onChoose) { open(placement, onChoose, null); }

    /**
     * Shows the browser. {@code onPlugin} receives a VST3 plugin the user picks; when it is null (a rig that
     * cannot run plugins) the plugin section is hidden.
     */
    void open(Placement placement, BiConsumer<EffectDesc, Placement> onChoose, PluginChoice onPlugin) {
        this.onChoose = onChoose;
        this.onPlugin = onPlugin;
        placementGroup.selectToggle(placement == Placement.BEFORE_AMP ? before : placement == Placement.AFTER_CAB ? after : auto);
        boolean withPlugins = plugins != null && onPlugin != null;
        Fx.setShown(pluginSection, withPlugins);
        if (withPlugins && plugins.available() && !plugins.scanned()) runScan();  // the first time: find them without being asked
        Fx.setShown(this, true);
        toFront();
        requestFocus();
    }

    void close() {
        Fx.setShown(this, false);
        onChoose = null;
        onPlugin = null;
    }

    // ------------------------------------------------------------------ plugins
    private void buildPluginSection() {
        Label heading = Controls.heading("Plugins");
        heading.getStyleClass().add("browser-category");
        Label hint = Controls.caption("VST3 effects installed on this PC. Each opens in its own window.");
        scan.setFocusTraversable(false);
        scan.setTooltip(new javafx.scene.control.Tooltip("Look again in Program Files\\Common Files\\VST3 (takes a few seconds)"));
        scan.setOnAction(e -> runScan());
        replaceAmp.setSelected(true);
        replaceAmp.setFocusTraversable(false);
        replaceAmp.setTooltip(new javafx.scene.control.Tooltip(
                "TH-U, AmpliTube, BIAS FX, Guitar Rig and the like bring their own amplifier and cabinet. With this on, adding one switches "
                        + "Byboby-lab's off so the guitar is not amplified twice. They can be switched on again on the board."));
        HBox head = new HBox(10, heading, hint, Controls.spacer(), scan);
        head.setAlignment(Pos.BASELINE_LEFT);
        pluginSection.getChildren().addAll(head, replaceAmp, pluginStatus, pluginCards);
        fillPluginCards();
    }

    private void runScan() {
        if (scanning || plugins == null || io == null) return;
        if (!plugins.available()) {
            fillPluginCards();
            return;
        }
        scanning = true;
        scan.setDisable(true);
        pluginStatus.setText("Looking for plugins...");
        Fx.setShown(pluginStatus, true);
        io.execute(() -> {
            String message;
            try {
                PluginScan result = plugins.scan();
                message = !result.error().isEmpty() ? result.error()
                        : result.failed().isEmpty() ? "" : result.failed().size() + " plugin file(s) could not be read: "
                                + result.failed().stream().map(f -> f.path() + " (" + f.error() + ")").reduce((a, b) -> a + "; " + b).orElse("");
            } catch (RuntimeException ex) {
                message = "The plugin scan failed: " + ex.getMessage();
            }
            String finalMessage = message;
            Fx.run(() -> {
                scanning = false;
                scan.setDisable(false);
                fillPluginCards();
                if (!finalMessage.isEmpty()) {
                    pluginStatus.setText(finalMessage);
                    Fx.setShown(pluginStatus, true);
                }
            });
        });
    }

    private void fillPluginCards() {
        pluginCards.getChildren().clear();
        if (!plugins.available()) {
            scan.setDisable(true);
            pluginStatus.setText("This version of Byboby-lab was built without plugin support.");
            Fx.setShown(pluginStatus, true);
            return;
        }
        List<PluginInfo> list = plugins.plugins();
        scan.setText(plugins.scanned() ? "Scan again" : "Scan for plugins");
        pluginStatus.setText(!plugins.scanned() ? "Not scanned yet." : list.isEmpty() ? "No VST3 effects were found in Common Files\\VST3." : "");
        Fx.setShown(pluginStatus, !pluginStatus.getText().isEmpty());
        for (PluginInfo p : list) pluginCards.getChildren().add(pluginCard(p));
    }

    private Node pluginCard(PluginInfo plugin) {
        Region swatch = new Region();
        swatch.getStyleClass().add("effect-swatch");
        String colour = EngineDescription.PLUGIN.color();
        swatch.setStyle("-fx-background-color: linear-gradient(to bottom, derive(" + colour + ", 25%), derive(" + colour + ", -25%));");
        Label name = new Label(plugin.name());
        name.getStyleClass().add("effect-name");
        boolean amp = PluginLibrary.isAmpSimulator(plugin);
        Label summary = Controls.caption(plugin.vendor() + (plugin.version().isEmpty() ? "" : "  ·  " + plugin.version())
                + (amp ? "\nAmp simulator" : "\n" + plugin.subCategories().replace("|", " · ")));
        summary.setPrefWidth(178);
        summary.setMaxWidth(178);
        summary.setMinHeight(30);
        summary.setPrefHeight(30);
        summary.setMaxHeight(30);
        summary.setAlignment(Pos.TOP_LEFT);
        java.util.Optional<PluginGuard.Blocked> blocked = guard == null ? java.util.Optional.empty() : guard.blockedEntry(plugin.path(), plugin.classId());
        Label kind = new Label(blocked.isPresent() ? "Switched off: it crashed Byboby-lab" : "VST3  ·  own window");
        kind.getStyleClass().addAll("caption", blocked.isPresent() ? "text-danger" : "faint");
        VBox text = new VBox(1, name, summary, kind);
        text.setAlignment(Pos.CENTER_LEFT);
        text.setMinWidth(178);
        HBox content = new HBox(10, swatch, text);
        content.setAlignment(Pos.CENTER_LEFT);
        Button card = new Button();
        card.setGraphic(content);
        card.getStyleClass().add("effect-card");
        card.setFocusTraversable(false);
        card.setAccessibleText("Add the plugin " + plugin.name());
        card.setTooltip(new javafx.scene.control.Tooltip(blocked.map(b -> PluginGuard.describe(b) + ". Added to the board it stays switched off until "
                + "you select it and choose \"Try it again\".\n").orElse("") + plugin.path()));
        card.setOnAction(e -> {
            PluginChoice handler = onPlugin;
            Placement placement = placementGroup.getSelectedToggle() == null ? Placement.AUTO : (Placement) placementGroup.getSelectedToggle().getUserData();
            boolean replace = amp && replaceAmp.isSelected();
            close();
            if (handler != null) handler.chosen(plugin, placement, replace);
        });
        return card;
    }

    boolean isOpen() { return isVisible(); }

    private ToggleButton choice(String text, Placement placement, String tooltip) {
        ToggleButton b = new ToggleButton(text);
        b.setToggleGroup(placementGroup);
        b.setUserData(placement);
        b.setFocusTraversable(false);
        b.setTooltip(new javafx.scene.control.Tooltip(tooltip));
        b.setOnAction(e -> b.setSelected(true));  // one of the three is always selected
        return b;
    }

    private Node card(EffectDesc effect) {
        Region swatch = new Region();
        swatch.getStyleClass().add("effect-swatch");
        swatch.setStyle("-fx-background-color: linear-gradient(to bottom, derive(" + effect.color() + ", 25%), derive(" + effect.color() + ", -25%));");
        Label name = new Label(effect.name());
        name.getStyleClass().add("effect-name");
        Label summary = Controls.caption(effect.summary());
        summary.setPrefWidth(178);  // a fixed width, so that the wrapped height is computed for the width the card really has
        summary.setMaxWidth(178);
        summary.setMinHeight(30);   // always two lines: a wrapping label has no dependable computed height inside a button
        summary.setPrefHeight(30);
        summary.setMaxHeight(30);
        summary.setAlignment(Pos.TOP_LEFT);
        Label controls = new Label(effect.params().size() + " controls");
        controls.getStyleClass().addAll("caption", "faint");
        VBox text = new VBox(1, name, summary, controls);
        text.setAlignment(Pos.CENTER_LEFT);
        text.setMinWidth(178);
        HBox content = new HBox(10, swatch, text);
        content.setAlignment(Pos.CENTER_LEFT);
        Button card = new Button();
        card.setGraphic(content);
        card.getStyleClass().add("effect-card");
        card.setFocusTraversable(false);
        card.setAccessibleText("Add " + effect.name().toLowerCase(Locale.ROOT));
        card.setOnAction(e -> {
            BiConsumer<EffectDesc, Placement> handler = onChoose;
            Placement placement = placementGroup.getSelectedToggle() == null ? Placement.AUTO : (Placement) placementGroup.getSelectedToggle().getUserData();
            close();
            if (handler != null) handler.accept(effect, placement);
        });
        return card;
    }
}
