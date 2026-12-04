package com.bybobylab.ui.music;

import com.bybobylab.app.AppPaths;
import com.bybobylab.library.ImportJob;
import com.bybobylab.library.Track;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

/**
 * Importing into the library from the interface: the file and folder choosers, the progress strip with its
 * Cancel button, the result message, and the check for files that have gone missing.
 */
final class ImportController {
    private final MusicUi ui;
    private final HBox strip;
    private final Label status = new Label();
    private final ProgressBar bar = new ProgressBar();
    private final AtomicReference<ImportJob.Progress> latest = new AtomicReference<>();
    private ImportJob running;

    ImportController(MusicUi ui) {
        this.ui = ui;
        Button cancel = Controls.button("Cancel", Icons.CLOSE);
        cancel.setOnAction(e -> {
            if (running != null) {
                running.cancel();
                status.setText("Cancelling after the current file...");
            }
        });
        bar.setPrefWidth(220);
        status.setMinWidth(0);
        HBox.setHgrow(status, Priority.ALWAYS);
        status.setMaxWidth(Double.MAX_VALUE);
        strip = new HBox(12, Icons.of(Icons.IMPORT, 15), status, bar, cancel);
        strip.getStyleClass().add("import-strip");
        strip.setAlignment(Pos.CENTER_LEFT);
        Fx.setShown(strip, false);
    }

    /** The progress strip; takes no space while no import is running. */
    Node strip() { return strip; }

    void chooseFiles() {
        List<Path> files = Dialogs.openFiles(ui.shell.window(), "Import audio files", musicFolder(), Dialogs.AUDIO_FILES);
        if (!files.isEmpty()) importPaths(files);
    }

    void chooseFolder() {
        Dialogs.chooseDirectory(ui.shell.window(), "Import a folder (including its sub-folders)", musicFolder()).ifPresent(folder -> importPaths(List.of(folder)));
    }

    private Path musicFolder() { return Path.of(ui.settings.getString(SettingKeys.MUSIC_FOLDER, AppPaths.defaultMusicDir().toString())); }

    /** Imports files and folders (from a chooser or dropped onto the workspace), showing progress. */
    void importPaths(List<Path> paths) {
        if (paths.isEmpty()) return;
        if (running != null && !running.isDone()) {
            ui.shell.toast("An import is already running - wait for it to finish or cancel it.", Shell.ToastKind.WARNING);
            return;
        }
        status.setText("Looking for audio files...");
        bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        Fx.setShown(strip, true);
        // progress arrives from the import thread once per file: only the newest report is shown, at display pace
        ImportJob job = ui.library.startImport(paths, progress -> {
            if (latest.getAndSet(progress) == null) Platform.runLater(this::showLatest);
        });
        running = job;
        Fx.then(job.future(), result -> finished(job, result), error -> {
            if (running == job) running = null;
            Fx.setShown(strip, false);
            Dialogs.error(ui.shell.window(), "The import failed", String.valueOf(error.getMessage()));
        });
    }

    private void showLatest() {
        ImportJob.Progress p = latest.getAndSet(null);
        if (p == null || running == null || running.isCancelled()) return;
        switch (p.phase()) {
            case SCANNING -> {
                status.setText("Looking for audio files...  " + p.done() + " found");
                bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            }
            case READING -> {
                status.setText("Importing " + (p.done() + 1) + " of " + p.total() + "  ·  " + p.current());
                bar.setProgress(p.fraction());
            }
            case FINISHED -> bar.setProgress(1);
        }
    }

    private void finished(ImportJob job, ImportJob.Result result) {
        if (running == job) running = null;
        Fx.setShown(strip, false);
        Shell.ToastKind kind = result.failed() > 0 ? Shell.ToastKind.WARNING : result.cancelled() ? Shell.ToastKind.INFO : Shell.ToastKind.SUCCESS;
        if (result.processed() == 0 && !result.cancelled()) {
            ui.shell.toast("No audio files were found (supported: MP3, WAV, FLAC, AIFF, AAC, M4A, OGG).", Shell.ToastKind.WARNING);
        } else {
            ui.shell.toast("Import " + (result.cancelled() ? "cancelled" : "finished") + ": " + result.summary(), kind);
        }
        if (!result.errors().isEmpty()) {
            StringBuilder text = new StringBuilder();
            result.errors().stream().limit(15).forEach(e -> text.append(e).append('\n'));
            if (result.errors().size() > 15) text.append("... and ").append(result.errors().size() - 15).append(" more");
            Dialogs.error(ui.shell.window(), MusicUi.count(result.errors().size(), "file") + " could not be imported", text.toString());
        }
    }

    /** Checks every track's file and reports how many are missing. */
    void checkMissingFiles() {
        ui.background(ui.library::detectMissingFiles, missing -> {
            if (missing == 0) ui.shell.toast("All files of the library are in place.", Shell.ToastKind.SUCCESS);
            else ui.shell.toast(MusicUi.count(missing, "file") + " of the library " + (missing == 1 ? "is" : "are")
                    + " missing. They are marked in the lists; \"Remove missing tracks\" clears them.", Shell.ToastKind.WARNING);
        });
    }

    /** Removes the tracks whose files are missing, after a fresh check and a confirmation. */
    void removeMissingTracks() {
        ui.background(() -> {
            ui.library.detectMissingFiles();
            return ui.library.missingTracks();
        }, missing -> {
            if (missing.isEmpty()) {
                ui.shell.toast("No tracks are missing.", Shell.ToastKind.INFO);
                return;
            }
            StringBuilder names = new StringBuilder();
            missing.stream().limit(8).forEach(t -> names.append("\n  ").append(t.displayLine()));
            if (missing.size() > 8) names.append("\n  ... and ").append(missing.size() - 8).append(" more");
            if (!Dialogs.confirm(ui.shell.window(), "Remove missing tracks", "The files of " + MusicUi.count(missing.size(), "track")
                    + " can no longer be found:" + names + "\n\nRemove them from the library?", "Remove")) return;
            List<Long> ids = missing.stream().map(Track::id).toList();
            ui.background(() -> {
                ui.library.removeTracks(ids);
                return ids.size();
            }, removed -> ui.shell.info(MusicUi.count(removed, "track") + " removed from the library"));
        });
    }
}
