package com.bybobylab.ui.recording;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.export.ExportService;
import com.bybobylab.guitar.RigEditor;
import com.bybobylab.guitar.RigLibrary;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.AudioFiles;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.ReampService;
import com.bybobylab.recording.Studio;
import com.bybobylab.recording.WaveformCache;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.paint.Color;
import javafx.stage.Window;

/**
 * What the views of the RECORDING and PROJECTS workspaces share: the services they talk to and the user
 * actions that need dialogs, background work and error reporting (opening and saving projects, importing
 * audio, track effects, starting and stopping a take). Views call these instead of repeating the plumbing.
 * JavaFX thread only.
 */
final class StudioUi {
    private static final Logger LOG = Logger.getLogger(StudioUi.class.getName());
    /** Module setting: copy imported files into the project's audio folder (default) or refer to them where they are. */
    static final String IMPORT_COPY_KEY = "recording.import.copyIntoProject";
    /** Module setting: which views the workspace shows ("timeline", "mixer", "both"). */
    static final String VIEW_KEY = "recording.view";

    final AppContext context;
    final Studio studio;
    final ProjectService projects;
    final SettingsService settings;
    final WaveformCache waveforms;
    final ExportService export;
    final ReampService reamp;
    final AudioDeviceService devices;
    final AudioEngine engine;
    final UiClock clock;
    /** Text and progress (0..1, negative = none) of the background job shown in the status bar. */
    final StringProperty busyText = new SimpleStringProperty("");
    final DoubleProperty busyProgress = new SimpleDoubleProperty(-1);

    StudioUi(AppContext context) {
        this.context = context;
        this.studio = context.get(Studio.class);
        this.projects = context.get(ProjectService.class);
        this.settings = context.settings();
        this.waveforms = context.get(WaveformCache.class);
        this.export = context.get(ExportService.class);
        this.reamp = context.get(ReampService.class);
        this.devices = context.devices();
        this.engine = context.engine();
        this.clock = context.get(UiClock.class);
    }

    Shell shell() { return context.get(Shell.class); }

    Window window() { return shell().window(); }

    Timeline timeline() { return studio.timeline(); }

    Optional<RigLibrary> rigs() { return context.find(RigLibrary.class); }

    static Color color(Track track) {
        try {
            return Color.web(track.color);
        } catch (RuntimeException e) {
            return Color.web(Track.PALETTE.get(0));
        }
    }

    static String message(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null && (t instanceof java.util.concurrent.CompletionException || t instanceof java.util.concurrent.ExecutionException)) t = t.getCause();
        return t.getMessage() == null || t.getMessage().isBlank() ? t.getClass().getSimpleName() : t.getMessage();
    }

    /**
     * One phrase saying where takes come from right now ("Source: input 1 of Swissonic Audio 2"), or why
     * nothing can be recorded ("No recording source: no audio device is running").
     */
    String recordingSource() {
        AudioStatus s = clock.statusProperty().get();
        if (!engine.isAvailable()) return "No recording source: the audio engine is not available";
        if (!s.running()) return "No recording source: no audio device is running";
        if (s.inputChannels() <= 0) return "No recording source: the audio device was opened without an input";
        int channel = Math.min(devices.inputChannel(), s.inputChannels() - 1);
        String name = channel < s.inputChannelNames().size() && !s.inputChannelNames().get(channel).isBlank() ? s.inputChannelNames().get(channel) : "input " + (channel + 1);
        return "Source: " + name + " of " + (s.inputName().isBlank() ? "the audio device" : s.inputName());
    }

    // ------------------------------------------------------------------ projects
    /** Asks for a name and a location, creates the project and opens it. */
    void newProject() {
        Dialog<ButtonType> dialog = Dialogs.style(new Dialog<>(), window());
        dialog.setTitle("New project");
        dialog.setHeaderText("New project");
        TextField name = new TextField("New Song");
        name.setPrefColumnCount(26);
        TextField location = new TextField(projects.projectsFolder().toString());
        location.setEditable(false);
        HBox.setHgrow(location, Priority.ALWAYS);
        Button browse = new Button("Browse...");
        browse.setOnAction(e -> Dialogs.chooseDirectory(dialog.getDialogPane().getScene().getWindow(), "Create the project in", Path.of(location.getText()))
                .ifPresent(p -> location.setText(p.toString())));
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(14));
        grid.addRow(0, new Label("Name"), name);
        grid.addRow(1, new Label("Location"), new HBox(8, location, browse));
        Label hint = new Label("A folder with this name is created there; it holds project.json and the audio, exports, presets and backups folders.");
        hint.getStyleClass().add("caption");
        hint.setWrapText(true);
        hint.setMaxWidth(430);
        grid.add(hint, 1, 2);
        dialog.getDialogPane().setContent(grid);
        ButtonType create = new ButtonType("Create", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(create, ButtonType.CANCEL);
        Platform.runLater(() -> {
            name.requestFocus();
            name.selectAll();
        });
        if (dialog.showAndWait().filter(b -> b == create).isEmpty()) return;
        String wanted = name.getText().trim();
        Path parent = Path.of(location.getText());
        whenSafeToLeave(() -> Fx.then(context.executors().onIo(() -> {
            Project p = projects.createProject(wanted, parent);
            projects.makeCurrent(p);
            return p;
        }), p -> {
            shell().show("recording");
            shell().toast("Created " + p.name, Shell.ToastKind.SUCCESS);
        }, error -> Dialogs.error(window(), "The project could not be created", message(error))));
    }

    /** Opens a project (offering recovery of autosaved work) and shows the RECORDING workspace. */
    void openProject(Path folder) {
        if (studio.recordState() != Studio.RecordState.IDLE) {
            shell().error("Stop the recording before opening another project.");
            return;
        }
        if (projects.isCurrent(folder)) {
            shell().show("recording");
            return;
        }
        whenSafeToLeave(() -> openWithRecoveryChoice(folder, true));
    }

    private void openWithRecoveryChoice(Path folder, boolean showWorkspace) {
        boolean recover = false;
        if (projects.hasRecoverableAutosave(folder)) {
            ButtonType yes = new ButtonType("Recover", ButtonBar.ButtonData.YES), no = new ButtonType("Open saved version", ButtonBar.ButtonData.NO);
            Alert alert = Dialogs.style(new Alert(Alert.AlertType.CONFIRMATION, "\"" + folder.getFileName() + "\" has autosaved changes that are newer than the saved project - "
                    + "Byboby-lab was probably closed without saving. Recover them?\n\nOpening the saved version discards the autosave.", yes, no, ButtonType.CANCEL), window());
            alert.setTitle("Recover unsaved changes?");
            alert.setHeaderText("Recover unsaved changes?");
            Optional<ButtonType> choice = alert.showAndWait();
            if (choice.isEmpty() || choice.get() == ButtonType.CANCEL) return;
            recover = choice.get() == yes;
        }
        boolean useAutosave = recover;
        Fx.then(context.executors().onIo(() -> {
            if (useAutosave) return projects.openRecovered(folder);
            projects.discardAutosave(folder);
            return projects.open(folder);
        }), p -> {
            if (showWorkspace) shell().show("recording");
            if (useAutosave) shell().toast("Recovered the unsaved changes of " + p.name + " - save to keep them", Shell.ToastKind.SUCCESS);
        }, error -> Dialogs.error(window(), "The project could not be opened", message(error)));
    }

    /** On start: reopens the project that was open last (setting "restore session"), without playing. */
    void restoreLastProject() {
        if (!settings.getBoolean(SettingKeys.RESTORE_SESSION, true) || projects.current().isPresent()) return;
        Fx.then(context.executors().onIo(projects::lastOpened), last -> {
            if (last.isPresent() && projects.current().isEmpty()) openWithRecoveryChoice(last.get(), false);
        }, error -> LOG.log(Level.WARNING, "The last project could not be looked up", error));
    }

    /**
     * Runs {@code next} once the open project may be left: immediately when it has no unsaved changes,
     * otherwise after the user chose to save (and the save succeeded) or not to save. Cancel does nothing.
     */
    void whenSafeToLeave(Runnable next) {
        Project current = projects.current().orElse(null);
        if (current == null || !current.dirty()) {
            next.run();
            return;
        }
        ButtonType save = new ButtonType("Save", ButtonBar.ButtonData.YES), discard = new ButtonType("Don't save", ButtonBar.ButtonData.NO);
        Alert alert = Dialogs.style(new Alert(Alert.AlertType.CONFIRMATION, "\"" + current.name + "\" has unsaved changes.", save, discard, ButtonType.CANCEL), window());
        alert.setTitle("Save changes?");
        alert.setHeaderText("Save changes?");
        Optional<ButtonType> choice = alert.showAndWait();
        if (choice.isEmpty() || choice.get() == ButtonType.CANCEL) return;
        if (choice.get() == save) {
            Fx.then(studio.save(), ok -> next.run(), error -> Dialogs.error(window(), "The project could not be saved", message(error)));
        } else {
            Path folder = current.folder();
            Fx.then(context.executors().onIo(() -> {
                projects.discardAutosave(folder);  // the user decided against these changes: do not offer them again
                return null;
            }), ok -> next.run(), error -> next.run());
        }
    }

    void saveProject() {
        if (timeline() == null) return;
        Fx.then(studio.save(), ok -> shell().toast("Saved " + timeline().project().name, Shell.ToastKind.SUCCESS),
                error -> Dialogs.error(window(), "The project could not be saved", message(error)));
    }

    /** "Save as": continues in a copy of the project (with its audio) under a new name. */
    void saveProjectAs() {
        Timeline tl = timeline();
        if (tl == null) return;
        Project p = tl.project();
        Dialogs.prompt(window(), "Save project as", "Name of the copy", p.name + " copy").ifPresent(name -> {
            busyText.set("Copying the project...");
            busyProgress.set(-2);
            Fx.then(context.executors().onIo(() -> projects.copyFilesForSaveAs(p, name)), folder -> {
                clearBusy();
                if (studio.timeline() != tl) return;
                projects.continueIn(p, folder, name);
                Fx.then(studio.save(), ok -> shell().toast("Now working in " + p.name, Shell.ToastKind.SUCCESS),
                        error -> Dialogs.error(window(), "The copy could not be saved", message(error)));
            }, error -> {
                clearBusy();
                Dialogs.error(window(), "The copy could not be created", message(error));
            });
        });
    }

    void clearBusy() {
        busyText.set("");
        busyProgress.set(-1);
    }

    /** Opens a folder in Windows Explorer; with a file, the folder is opened with the file selected. */
    void showInExplorer(Path path) {
        context.executors().onIo(() -> {
            try {
                if (Files.isDirectory(path)) new ProcessBuilder("explorer.exe", path.toString()).start();
                else if (Files.exists(path)) new ProcessBuilder("explorer.exe", "/select," + path).start();
                else shell().error(path + " does not exist.");
            } catch (IOException e) {
                shell().error("Explorer could not be opened: " + e.getMessage());
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ tracks
    void addTrack() {
        Timeline tl = timeline();
        if (tl == null) return;
        try {
            Track t = tl.addTrack(null);
            tl.selectTrack(t.id);
        } catch (IllegalStateException e) {
            shell().error(e.getMessage());
        }
    }

    void renameTrack(String trackId) {
        Timeline tl = timeline();
        if (tl == null) return;
        tl.project().track(trackId).flatMap(t -> Dialogs.prompt(window(), "Rename track", "Name", t.name)).ifPresent(name -> tl.renameTrack(trackId, name));
    }

    void deleteTrack(String trackId) {
        Timeline tl = timeline();
        if (tl == null) return;
        Track t = tl.project().track(trackId).orElse(null);
        if (t == null) return;
        if (!t.clips.isEmpty() && !Dialogs.confirm(window(), "Delete track?", "\"" + t.name + "\" and its " + t.clips.size()
                + " clip(s) are removed from the project. The audio files stay in the project folder, and the step can be undone.", "Delete")) return;
        tl.deleteTrack(trackId);
    }

    /** Opens the pedalboard editor on the insert rig of a track. Without the GUITAR part there is no editor; the FX menu still works. */
    void editTrackFx(String trackId, javafx.scene.Node anchor) {
        Timeline tl = timeline();
        Track t = tl == null ? null : tl.project().track(trackId).orElse(null);
        if (t == null) return;
        Optional<RigEditor> editor = context.find(RigEditor.class);
        if (editor.isEmpty()) {
            fxMenu(trackId).show(anchor, javafx.geometry.Side.BOTTOM, 0, 2);
            return;
        }
        RigModel initial = t.rig != null ? t.rig.copy() : rigs().map(RigLibrary::currentRig).orElseGet(() -> RigModel.defaultRig(engine.description()));
        editor.get().edit(window(), "Track effects - " + t.name, initial).ifPresent(rig -> tl.setTrackRig(trackId, rig));
    }

    /** Everything that can be done with a track's insert effects. */
    ContextMenu fxMenu(String trackId) {
        ContextMenu menu = new ContextMenu();
        Timeline tl = timeline();
        Track t = tl == null ? null : tl.project().track(trackId).orElse(null);
        if (t == null) return menu;
        boolean hasEditor = context.find(RigEditor.class).isPresent();
        MenuItem edit = new MenuItem(hasEditor ? "Edit effects..." : "Edit effects... (needs the GUITAR part)");
        edit.setDisable(!hasEditor);
        edit.setOnAction(e -> editTrackFx(trackId, null));
        menu.getItems().add(edit);
        rigs().ifPresent(library -> {
            MenuItem current = new MenuItem("Use the current guitar rig" + (library.currentRigName().isBlank() ? "" : " (" + library.currentRigName() + ")"));
            current.setOnAction(e -> tl.setTrackRig(trackId, library.currentRig()));
            Menu presets = new Menu("Load a preset");
            for (RigLibrary.NamedRig preset : library.presets()) {
                MenuItem item = new MenuItem(preset.name());
                item.setOnAction(e -> tl.setTrackRig(trackId, preset.rig()));
                presets.getItems().add(item);
            }
            presets.setDisable(presets.getItems().isEmpty());
            menu.getItems().addAll(current, presets);
        });
        MenuItem basic = new MenuItem("Insert the default rig (clean amplifier and cabinet)");
        basic.setOnAction(e -> tl.setTrackRig(trackId, RigModel.defaultRig(engine.description())));
        CheckMenuItem enabled = new CheckMenuItem("Effects on");
        enabled.setSelected(t.hasActiveRig());
        enabled.setDisable(t.rig == null);
        enabled.setOnAction(e -> tl.setTrackRigEnabled(trackId, enabled.isSelected()));
        MenuItem remove = new MenuItem("Remove effects");
        remove.setDisable(t.rig == null);
        remove.setOnAction(e -> tl.setTrackRig(trackId, null));
        menu.getItems().addAll(basic, new SeparatorMenuItem(), enabled, remove);
        return menu;
    }

    /** One line describing a track's insert rig. */
    String rigSummary(Track t) {
        if (t.rig == null) return "No insert effects";
        long pedals = t.rig.pedals.stream().filter(p -> p.enabled).count();
        String amp = t.rig.amp.enabled ? engine.description().amp().models().stream().filter(m -> m.id().equals(t.rig.amp.model)).map(m -> m.name()).findFirst().orElse(t.rig.amp.model) : "no amplifier";
        return pedals + (pedals == 1 ? " pedal, " : " pedals, ") + amp + (t.rig.cab.enabled ? " + cabinet" : "") + (t.rigEnabled ? "" : " (bypassed)");
    }

    // ------------------------------------------------------------------ import
    void chooseAndImport() {
        Timeline tl = timeline();
        if (tl == null) return;
        List<Path> files = Dialogs.openFiles(window(), "Import audio", null, Dialogs.AUDIO_FILES);
        if (!files.isEmpty()) importFiles(files, null, 0.0);
    }

    private record Imported(Path source, Path stored, double seconds) {}

    /**
     * Brings audio files into the project in the background (copying them into its audio folder unless the
     * user switched that off) and places them on the timeline: on {@code trackId} one after another starting
     * at {@code start}, or - when {@code trackId} is null - each on a new track of its own at {@code start}.
     */
    void importFiles(List<Path> files, String trackId, double start) {
        Timeline tl = timeline();
        if (tl == null) {
            shell().error("Open or create a project before importing audio.");
            return;
        }
        List<Path> audio = files.stream().filter(f -> Files.isRegularFile(f) && AudioFiles.isAudioFile(f)).toList();
        if (audio.isEmpty()) {
            shell().toast("None of these files is an audio file Byboby-lab can read (WAV, MP3, FLAC, AIFF, OGG, M4A, WMA).", Shell.ToastKind.WARNING);
            return;
        }
        boolean copy = settings.getBoolean(IMPORT_COPY_KEY, true);
        Project project = tl.project();
        busyText.set(copy ? "Copying " + audio.size() + " file(s) into the project..." : "Reading " + audio.size() + " file(s)...");
        busyProgress.set(0);
        double[] shown = {0};
        CompletableFuture<List<Imported>> job = context.executors().onIo(() -> {
            List<Imported> done = new ArrayList<>();
            for (int i = 0; i < audio.size(); i++) {
                int index = i;
                Path stored = projects.importAudio(project, audio.get(i), copy, p -> {
                    double overall = (index + p) / audio.size();
                    if (overall - shown[0] >= 0.01 || overall >= 1.0) {
                        shown[0] = overall;
                        Platform.runLater(() -> { if (busyProgress.get() >= 0) busyProgress.set(overall); });
                    }
                });
                done.add(new Imported(audio.get(i), stored, AudioFiles.duration(engine, stored)));
            }
            return done;
        });
        Fx.then(job, list -> {
            clearBusy();
            if (studio.timeline() != tl) return;  // another project was opened meanwhile; the copies stay in the old project's folder
            List<String> unreadable = new ArrayList<>();
            int[] placed = {0};
            try {
                tl.compound("Import audio", () -> {
                    double at = Math.max(0.0, start);
                    for (Imported file : list) {
                        String name = AudioFiles.baseName(file.source());
                        if (!(file.seconds() > 0.0)) {
                            unreadable.add(file.source().getFileName().toString());
                            continue;
                        }
                        String target = trackId != null && project.track(trackId).isPresent() ? trackId : tl.addTrack(name).id;
                        if (tl.addClip(target, project.relativize(file.stored()), name, at, file.seconds()) != null) placed[0]++;
                        if (trackId != null) at += file.seconds();
                    }
                });
            } catch (IllegalStateException e) {
                shell().error(e.getMessage());
            }
            if (!unreadable.isEmpty()) shell().error("Could not be read as audio: " + String.join(", ", unreadable));
            else if (placed[0] > 0) shell().toast("Imported " + placed[0] + " file(s)" + (copy ? " into the project" : " (linked, not copied)"), Shell.ToastKind.SUCCESS);
        }, error -> {
            clearBusy();
            Dialogs.error(window(), "Import failed", message(error));
        });
    }

    // ------------------------------------------------------------------ recording
    /** Starts a take on the armed track, or stops the one in progress. Problems are shown to the user. */
    void toggleRecord() {
        switch (studio.recordState()) {
            case IDLE -> Fx.then(studio.startRecording(), plan -> { }, error -> shell().error(message(error)));
            case RECORDING -> studio.stopRecording();  // the outcome arrives as a Studio.Recorded / RecordingFailed event
            default -> { }  // starting or stopping: the button press is ignored for that moment
        }
    }
}
