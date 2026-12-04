package com.bybobylab.ui;

import javafx.scene.Node;
import javafx.scene.input.KeyCombination;
import javafx.stage.Window;

/** What workspaces may ask of the main window. Registered in the application context by the shell. */
public interface Shell {
    enum ToastKind { INFO, SUCCESS, WARNING, ERROR }

    /** Switches to the workspace with the given id. */
    void show(String workspaceId);

    String activeWorkspaceId();

    /** Brief non-modal message at the bottom of the workspace area. Callable from any thread. */
    void toast(String message, ToastKind kind);

    default void info(String message) { toast(message, ToastKind.INFO); }

    default void error(String message) { toast(message, ToastKind.ERROR); }

    /** Owner window for dialogs and file choosers. */
    Window window();

    /** Replaces the right inspector's content for the active workspace (null hides it). */
    void setInspector(Node content);

    /** Application-wide keyboard shortcut. The action runs on the JavaFX thread unless a text field has focus. */
    void registerShortcut(String actionId, String description, KeyCombination defaultKeys, Runnable action);

    /** Shows or leaves the compact mini-player window (provided by the music module, if present). */
    void setMiniPlayerProvider(Runnable toggleMiniPlayer);
}
