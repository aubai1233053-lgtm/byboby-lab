package com.bybobylab.ui.recording;

import com.bybobylab.guitar.RigEditor;
import com.bybobylab.guitar.RigLibrary;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.Track;
import com.bybobylab.recording.ReampService;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Path;
import java.util.Optional;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * The re-amp dialog: choose a tone for the dry DI recording of a take - a preset, the rig that is live in
 * the GUITAR workspace, the track's insert rig, or any of them edited - and render it offline. The result
 * becomes the new active take next to the original, so the two can be compared by switching takes.
 */
final class ReampPanel extends VBox {
    /** One tone on offer. */
    private record Tone(String label, String name, RigModel rig) {}

    private final StudioUi ui;
    private final Runnable close;
    private final Label summary = Controls.caption("");
    private final ListView<Tone> tones = new ListView<>();
    private final Label note = Controls.caption("");
    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label("");
    private final Button render = Controls.primaryButton("Re-amp", Icons.AMP), cancel = new Button("Close"), edit = Controls.button("Edit tone...", Icons.EDIT);
    private String clipId;
    private boolean running;

    ReampPanel(StudioUi ui, Runnable close) {
        this.ui = ui;
        this.close = close;
        getStyleClass().addAll("panel", "rec-dialog");
        setSpacing(12);
        setMaxSize(560, USE_PREF_SIZE);
        tones.setPrefHeight(230);
        tones.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(Tone tone, boolean empty) {
                super.updateItem(tone, empty);
                setText(empty || tone == null ? null : tone.label());
            }
        });
        progress.setMaxWidth(Double.MAX_VALUE);
        status.setWrapText(true);
        status.getStyleClass().add("caption");
        edit.setOnAction(e -> editSelected());
        render.setOnAction(e -> start());
        cancel.setOnAction(e -> {
            if (running) {
                ui.reamp.cancel();
                status.setText("Cancelling...");
            } else {
                close.run();
            }
        });
        HBox buttons = new HBox(8, edit, Controls.spacer(), cancel, render);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        getChildren().addAll(Controls.title("Re-amp"), summary, Controls.heading("Tone"), tones, note, progress, status, buttons);
        ui.clock.whileShowing(this, () -> { if (running) progress.setProgress(ui.reamp.progress()); });
    }

    /** Lists the tones available right now for the given clip; called each time the dialog is opened. */
    void prepare(String clipId) {
        this.clipId = clipId;
        Timeline tl = ui.timeline();
        Clip clip = tl == null ? null : tl.project().clip(clipId).orElse(null);
        if (clip == null) return;
        Track track = tl.project().trackOfClip(clipId).orElseThrow();
        summary.setText("\"" + (clip.name.isBlank() ? track.name : clip.name) + "\" was recorded together with its dry DI signal (" + clip.diFile
                + "). The DI is played through the tone you choose and the result is added as a new take in the same place. "
                + "The original take is kept - switch between them in the inspector or the clip menu to compare.");
        tones.getItems().clear();
        Optional<RigLibrary> library = ui.rigs();
        library.ifPresent(l -> {
            String current = l.currentRigName().isBlank() ? "unsaved" : l.currentRigName();
            tones.getItems().add(new Tone("Current guitar rig  (" + current + ")", l.currentRigName().isBlank() ? "Current rig" : l.currentRigName(), l.currentRig()));
        });
        if (track.rig != null) tones.getItems().add(new Tone("Insert effects of track \"" + track.name + "\"", track.name + " FX", track.rig.copy()));
        library.ifPresent(l -> {
            for (RigLibrary.NamedRig preset : l.presets()) {
                tones.getItems().add(new Tone(preset.name() + (preset.category() == null || preset.category().isBlank() ? "" : "   -   " + preset.category()), preset.name(), preset.rig()));
            }
        });
        tones.getItems().add(new Tone("Default rig  (clean amplifier, 1x12 cabinet)", "Clean", RigModel.defaultRig(ui.engine.description())));
        tones.getSelectionModel().select(0);
        tones.setPrefHeight(Math.max(64, Math.min(240, tones.getItems().size() * 30 + 6)));
        boolean hasEditor = ui.context.find(RigEditor.class).isPresent();
        edit.setDisable(!hasEditor);
        note.setText(library.isEmpty() || !hasEditor
                ? "Presets and the pedalboard editor come from the GUITAR part of Byboby-lab, which is not loaded in this session."
                : "\"Edit tone\" opens the pedalboard, amplifier and cabinet editor on a copy of the selected tone.");
        if (!running) {
            progress.setProgress(0);
            status.setText(ui.engine.isAvailable() ? "" : "The audio engine is not available: " + ui.engine.unavailableReason());
        }
    }

    private void editSelected() {
        Tone tone = tones.getSelectionModel().getSelectedItem();
        Optional<RigEditor> editor = ui.context.find(RigEditor.class);
        if (tone == null || editor.isEmpty()) return;
        editor.get().edit(ui.window(), "Re-amp tone", tone.rig()).ifPresent(rig -> {
            String base = tone.name().replaceAll(" \\(edited\\)$", "");
            Tone edited = new Tone("Edited: " + base, base + " (edited)", rig);
            tones.getItems().add(0, edited);
            tones.getSelectionModel().select(edited);
        });
    }

    private void start() {
        Timeline tl = ui.timeline();
        Tone tone = tones.getSelectionModel().getSelectedItem();
        if (tl == null || running || tone == null) return;
        Project project = tl.project();
        Clip clip = project.clip(clipId).map(Clip::copy).orElse(null);
        if (clip == null) {
            status.setText("The clip no longer exists.");
            return;
        }
        Path out = ui.reamp.targetFor(project, clip, tone.name());
        setRunning(true);
        status.setText("Rendering the DI through \"" + tone.name() + "\"...");
        Fx.then(ui.context.executors().onIo(() -> ui.reamp.render(project, clip, tone.rig(), out)), outcome -> {
            setRunning(false);
            if (!outcome.ok()) {
                progress.setProgress(0);
                status.setText(outcome.error());
                return;
            }
            progress.setProgress(1);
            Clip added = ui.timeline() == tl ? ui.reamp.addTake(tl, clipId, outcome, tone.name()) : null;
            if (added == null) {
                status.setText("The re-amped file was written to " + out + ", but the clip it belongs to no longer exists.");
                return;
            }
            tl.selectClip(added.id, false);
            ui.shell().toast("Re-amped with " + tone.name() + " - take " + added.takeNumber + " is now active", Shell.ToastKind.SUCCESS);
            close.run();
        }, error -> {
            setRunning(false);
            status.setText("Re-amping failed: " + StudioUi.message(error));
        });
    }

    private void setRunning(boolean now) {
        running = now;
        render.setDisable(now);
        tones.setDisable(now);
        edit.setDisable(now || ui.context.find(RigEditor.class).isEmpty());
        cancel.setText(now ? "Cancel" : "Close");
    }

    boolean running() { return running; }
}
