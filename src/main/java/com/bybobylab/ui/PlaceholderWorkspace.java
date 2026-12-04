package com.bybobylab.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/** A workspace with a single message. Used only while a module has nothing to show (for example no audio engine). */
public final class PlaceholderWorkspace implements Workspace {
    private final String id, title, icon, message;
    private final int order;
    private VBox root;

    public PlaceholderWorkspace(String id, String title, String icon, int order, String message) {
        this.id = id;
        this.title = title;
        this.icon = icon;
        this.order = order;
        this.message = message;
    }

    @Override public String id() { return id; }

    @Override public String title() { return title; }

    @Override public String iconPath() { return icon; }

    @Override public int order() { return order; }

    @Override
    public Node content() {
        if (root == null) {
            Label label = new Label(message);
            label.getStyleClass().add("placeholder-text");
            root = new VBox(label);
            root.setAlignment(Pos.CENTER);
            root.getStyleClass().add("workspace");
        }
        return root;
    }
}
