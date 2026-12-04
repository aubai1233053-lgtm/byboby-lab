package com.bybobylab.ui.controls;

import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Factory for the small building blocks every workspace uses, so that they look the same everywhere. */
public final class Controls {
    private Controls() {}

    /** Borderless square button showing an icon. */
    public static Button iconButton(String iconPath, String tooltip) { return iconButton(iconPath, tooltip, 16); }

    public static Button iconButton(String iconPath, String tooltip, double iconSize) {
        Button b = new Button();
        b.setGraphic(Icons.of(iconPath, iconSize));
        b.getStyleClass().add("icon-button");
        if (tooltip != null && !tooltip.isEmpty()) b.setTooltip(new Tooltip(tooltip));
        b.setFocusTraversable(false);
        return b;
    }

    /** Button with an icon and a caption. */
    public static Button button(String text, String iconPath) {
        Button b = new Button(text);
        if (iconPath != null) b.setGraphic(Icons.of(iconPath, 14));
        return b;
    }

    /** The emphasised action of a panel (electric blue). */
    public static Button primaryButton(String text, String iconPath) {
        Button b = button(text, iconPath);
        b.getStyleClass().add("primary");
        return b;
    }

    public static ToggleButton iconToggle(String iconPath, String tooltip) {
        ToggleButton b = new ToggleButton();
        b.setGraphic(Icons.of(iconPath, 16));
        b.getStyleClass().add("icon-toggle");
        if (tooltip != null && !tooltip.isEmpty()) b.setTooltip(new Tooltip(tooltip));
        b.setFocusTraversable(false);
        return b;
    }

    /** Hardware-style latching switch: lit when selected. Add "mute", "solo" or "record" for their colours. */
    public static ToggleButton ledToggle(String text) {
        ToggleButton b = new ToggleButton(text);
        b.getStyleClass().add("led-toggle");
        b.setFocusTraversable(false);
        return b;
    }

    /** Section heading inside a panel (small caps, dim). */
    public static Label heading(String text) {
        Label l = new Label(text == null ? "" : text.toUpperCase());
        l.getStyleClass().add("heading");
        return l;
    }

    /** Large title at the top of a workspace. */
    public static Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("title");
        return l;
    }

    /** Secondary explanatory text. */
    public static Label caption(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("caption");
        l.setWrapText(true);
        return l;
    }

    /** Monospaced numeric display (positions, levels, rates). */
    public static Label readout(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("readout");
        return l;
    }

    /** A bordered surface with an optional heading. */
    public static VBox panel(String heading, Node... content) {
        VBox box = new VBox(8);
        box.getStyleClass().add("panel");
        if (heading != null && !heading.isEmpty()) box.getChildren().add(heading(heading));
        box.getChildren().addAll(content);
        return box;
    }

    /** Label on the left, control on the right - one row of a settings form. */
    public static HBox formRow(String label, Node control) {
        Label l = new Label(label);
        l.getStyleClass().add("form-label");
        l.setMinWidth(150);
        l.setPrefWidth(150);
        HBox row = new HBox(12, l, control);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(control, Priority.SOMETIMES);
        return row;
    }

    public static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        VBox.setVgrow(r, Priority.ALWAYS);
        return r;
    }

    public static Region gap(double size) {
        Region r = new Region();
        r.setMinSize(size, size);
        r.setPrefSize(size, size);
        return r;
    }

    /** Mixer-style fader, position 0..1 (see {@code Fx.faderToDb}). */
    public static Slider fader(Orientation orientation) {
        Slider s = new Slider(0, 1, 0.75);
        s.setOrientation(orientation);
        s.getStyleClass().add("fader");
        s.setFocusTraversable(false);
        return s;
    }

    public static HBox row(double spacing, Node... nodes) {
        HBox h = new HBox(spacing, nodes);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    public static VBox column(double spacing, Node... nodes) { return new VBox(spacing, nodes); }

    public static <T extends Region> T padded(T region, double padding) {
        region.setPadding(new Insets(padding));
        return region;
    }

    /** Small rounded status tag ("ASIO", "48 kHz", "REC"). Style classes: "ok", "warn", "danger", "accent". */
    public static Label chip(String text, String styleClass) {
        Label l = new Label(text);
        l.getStyleClass().add("chip");
        if (styleClass != null && !styleClass.isEmpty()) l.getStyleClass().add(styleClass);
        return l;
    }
}
