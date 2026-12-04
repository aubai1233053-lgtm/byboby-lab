package com.bybobylab.ui.controls;

import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.paint.Color;

/**
 * The Stage Glass palette. CSS-styled nodes take their colours from {@code styles/bybobylab.css};
 * canvas-drawn controls (knobs, meters, waveforms, timeline) use the constants below so both always match.
 * A canvas cannot be see-through the way a CSS surface is (most of them paint their own background every
 * frame), so the surface constants are the opaque colours that glass has over the dark room.
 */
public final class Theme {
    private Theme() {}

    public static final String STYLESHEET = Theme.class.getResource("/styles/bybobylab.css").toExternalForm();
    public static final String GRAPHITE = Theme.class.getResource("/styles/theme-graphite.css").toExternalForm();

    // surfaces
    public static final Color BG0 = Color.web("#04060c");      // smoked well: meter wells, timeline background
    public static final Color BG1 = Color.web("#0a0e18");      // the room behind the glass
    public static final Color BG2 = Color.web("#121827");      // glass as it looks over the room
    public static final Color BG3 = Color.web("#1a2235");      // raised glass
    public static final Color BG4 = Color.web("#263049");      // hover / controls
    public static final Color LINE = Color.web("#2d3852");     // borders and dividers
    public static final Color LINE_SOFT = Color.web("#1c2437");
    // text
    public static final Color TEXT = Color.web("#f2f6fc");
    public static final Color TEXT_DIM = Color.web("#a9b6ca");
    public static final Color TEXT_FAINT = Color.web("#6b7890");
    // accents
    public static final Color ACCENT = Color.web("#4db8ff");   // ice blue
    public static final Color CYAN = Color.web("#49e8e2");
    public static final Color OK = Color.web("#3fdc94");
    public static final Color WARN = Color.web("#f7bd4a");
    public static final Color DANGER = Color.web("#ff5567");
    public static final Color METAL_HI = Color.web("#5a6782");  // knob bodies, lit edges
    public static final Color METAL_LO = Color.web("#141a29");

    public static final String FONT_UI = "Segoe UI";
    public static final String FONT_MONO = "Consolas";

    /** Applies the base stylesheet, the workspace stylesheets and the optional graphite variant to a scene. */
    public static void apply(Scene scene, String themeName) {
        scene.getStylesheets().setAll(STYLESHEET);
        for (String name : new String[] {"music", "guitar", "recording", "practice"}) {
            java.net.URL url = Theme.class.getResource("/styles/" + name + ".css");
            if (url != null) scene.getStylesheets().add(url.toExternalForm());
        }
        if ("graphite".equalsIgnoreCase(themeName)) scene.getStylesheets().add(GRAPHITE);
    }

    public static void apply(Parent root) {
        if (!root.getStylesheets().contains(STYLESHEET)) root.getStylesheets().add(STYLESHEET);
    }
}
