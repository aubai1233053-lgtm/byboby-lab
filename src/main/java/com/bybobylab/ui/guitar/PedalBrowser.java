package com.bybobylab.ui.guitar;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.effects.EffectCatalog;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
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

    private final ToggleGroup placementGroup = new ToggleGroup();
    private final ToggleButton auto = choice("Usual place", Placement.AUTO, "Delay and reverb after the amplifier, everything else in front of it");
    private final ToggleButton before = choice("Before the amp", Placement.BEFORE_AMP, "The pedal goes in front of the amplifier");
    private final ToggleButton after = choice("After the cab", Placement.AFTER_CAB, "The pedal goes after amplifier and cabinet");
    private BiConsumer<EffectDesc, Placement> onChoose;

    PedalBrowser(EngineDescription description) {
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
    void open(Placement placement, BiConsumer<EffectDesc, Placement> onChoose) {
        this.onChoose = onChoose;
        placementGroup.selectToggle(placement == Placement.BEFORE_AMP ? before : placement == Placement.AFTER_CAB ? after : auto);
        Fx.setShown(this, true);
        toFront();
        requestFocus();
    }

    void close() {
        Fx.setShown(this, false);
        onChoose = null;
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
