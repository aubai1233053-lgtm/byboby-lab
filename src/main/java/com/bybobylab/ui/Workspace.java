package com.bybobylab.ui;

import javafx.scene.Node;

/**
 * One entry of the left navigation and the screen it shows. Implementations create their nodes lazily
 * (on first call) and return the same instances afterwards. All methods are called on the JavaFX thread.
 */
public interface Workspace {
    /** Stable id: "music", "guitar", "recording", "practice", "presets", "projects", "settings". */
    String id();

    /** Navigation label, upper case by convention ("MUSIC"). */
    String title();

    /** SVG path for the navigation icon, see {@link com.bybobylab.ui.controls.Icons}. */
    String iconPath();

    /** Position in the navigation (ascending). */
    int order();

    /** The central view. */
    Node content();

    /** Context-sensitive panel shown in the right inspector, or null for none. */
    default Node inspector() { return null; }

    /** What the bottom transport bar controls while this workspace is active; null = the music player. */
    default TransportController transport() { return null; }

    default void onShown() {}

    default void onHidden() {}

    /**
     * Names of additional views (tabs, sub-pages) to capture when the application renders verification
     * screenshots ({@code --screenshots=DIR}); the default view is always captured.
     */
    default java.util.List<String> screenshotStates() { return java.util.List.of(); }

    /** Switches to one of the views named by {@link #screenshotStates()}. */
    default void showScreenshotState(String state) {}
}
