package com.bybobylab.ui.controls;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextInputDialog;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Window;

/** Themed dialogs and file choosers. Call on the JavaFX thread. */
public final class Dialogs {
    private Dialogs() {}

    /** Applies the Byboby-lab stylesheet and owner to any dialog. */
    public static <T extends Dialog<?>> T style(T dialog, Window owner) {
        if (owner != null) dialog.initOwner(owner);
        dialog.getDialogPane().getStylesheets().add(Theme.STYLESHEET);
        dialog.getDialogPane().getStyleClass().add("bybobylab-dialog");
        return dialog;
    }

    public static void info(Window owner, String title, String message) { show(owner, Alert.AlertType.INFORMATION, title, message); }

    public static void error(Window owner, String title, String message) { show(owner, Alert.AlertType.ERROR, title, message); }

    private static void show(Window owner, Alert.AlertType type, String title, String message) {
        Alert alert = style(new Alert(type, message, ButtonType.OK), owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.showAndWait();
    }

    /** Asks a yes/no question; {@code action} labels the confirming button ("Delete"). */
    public static boolean confirm(Window owner, String title, String message, String action) {
        ButtonType yes = new ButtonType(action == null ? "OK" : action, javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        Alert alert = style(new Alert(Alert.AlertType.CONFIRMATION, message, yes, ButtonType.CANCEL), owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        return alert.showAndWait().filter(b -> b == yes).isPresent();
    }

    /** Asks for a line of text; empty when cancelled or left blank. */
    public static Optional<String> prompt(Window owner, String title, String label, String initial) {
        TextInputDialog dialog = style(new TextInputDialog(initial == null ? "" : initial), owner);
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        dialog.setContentText(label);
        return dialog.showAndWait().map(String::trim).filter(s -> !s.isEmpty());
    }

    public static final FileChooser.ExtensionFilter AUDIO_FILES =
            new FileChooser.ExtensionFilter("Audio files", "*.mp3", "*.wav", "*.flac", "*.aiff", "*.aif", "*.m4a", "*.aac", "*.ogg", "*.wma");
    public static final FileChooser.ExtensionFilter WAV_FILES = new FileChooser.ExtensionFilter("WAV audio", "*.wav");
    public static final FileChooser.ExtensionFilter IR_FILES = new FileChooser.ExtensionFilter("Impulse responses", "*.wav", "*.aiff", "*.aif", "*.flac");
    public static final FileChooser.ExtensionFilter JSON_FILES = new FileChooser.ExtensionFilter("Byboby-lab files", "*.json", "*.bybobylabpreset", "*.sonorapreset");

    public static Optional<Path> openFile(Window owner, String title, Path initialDir, FileChooser.ExtensionFilter... filters) {
        FileChooser chooser = chooser(title, initialDir, filters);
        File f = chooser.showOpenDialog(owner);
        return f == null ? Optional.empty() : Optional.of(f.toPath());
    }

    public static List<Path> openFiles(Window owner, String title, Path initialDir, FileChooser.ExtensionFilter... filters) {
        FileChooser chooser = chooser(title, initialDir, filters);
        List<File> files = chooser.showOpenMultipleDialog(owner);
        return files == null ? List.of() : files.stream().map(File::toPath).toList();
    }

    public static Optional<Path> saveFile(Window owner, String title, Path initialDir, String suggestedName, FileChooser.ExtensionFilter... filters) {
        FileChooser chooser = chooser(title, initialDir, filters);
        if (suggestedName != null) chooser.setInitialFileName(suggestedName);
        File f = chooser.showSaveDialog(owner);
        return f == null ? Optional.empty() : Optional.of(f.toPath());
    }

    public static Optional<Path> chooseDirectory(Window owner, String title, Path initialDir) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(title);
        if (initialDir != null && Files.isDirectory(initialDir)) chooser.setInitialDirectory(initialDir.toFile());
        File f = chooser.showDialog(owner);
        return f == null ? Optional.empty() : Optional.of(f.toPath());
    }

    private static FileChooser chooser(String title, Path initialDir, FileChooser.ExtensionFilter... filters) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        if (initialDir != null && Files.isDirectory(initialDir)) chooser.setInitialDirectory(initialDir.toFile());
        chooser.getExtensionFilters().addAll(filters);
        return chooser;
    }
}
