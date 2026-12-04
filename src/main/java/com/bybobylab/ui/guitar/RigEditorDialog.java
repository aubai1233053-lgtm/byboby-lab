package com.bybobylab.ui.guitar;

import com.bybobylab.app.AppContext;
import com.bybobylab.guitar.DetachedRigTarget;
import com.bybobylab.guitar.RigEditor;
import com.bybobylab.guitar.RigService;
import com.bybobylab.guitar.RigSummary;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * The {@link RigEditor} other modules use: a modal window with the same pedalboard, amplifier and
 * cabinet components as the GUITAR workspace, working on a {@link DetachedRigTarget}. Nothing in it
 * reaches the audio engine or the live guitar rig; the edited model is returned when the user confirms.
 */
public final class RigEditorDialog implements RigEditor {
    private final AppContext context;

    public RigEditorDialog(AppContext context) { this.context = context; }

    @Override
    public Optional<RigModel> edit(Window owner, String title, RigModel initial) {
        DetachedRigTarget target = new DetachedRigTarget(context.engine().description(), initial);
        Stage stage = new Stage();
        if (owner != null) stage.initOwner(owner);
        stage.initModality(owner == null ? Modality.APPLICATION_MODAL : Modality.WINDOW_MODAL);
        stage.setTitle(title == null || title.isBlank() ? "Edit rig" : title);
        boolean[] confirmed = {false};
        Editor editor = new Editor(context, target, stage.getTitle(), () -> stage, ok -> {
            if (!ok && target.canUndo() && !confirmDiscard(stage)) return;
            confirmed[0] = ok;
            stage.close();
        });
        stage.setOnCloseRequest(e -> {
            if (target.canUndo() && !confirmDiscard(stage)) e.consume();
        });
        Scene scene = new Scene(editor, 1180, 700);
        Theme.apply(scene, context.settings().getString(SettingKeys.THEME, "dark"));
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.Z, KeyCombination.CONTROL_DOWN), target::undo);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.Y, KeyCombination.CONTROL_DOWN), target::redo);
        stage.setScene(scene);
        stage.setMinWidth(900);
        stage.setMinHeight(560);
        stage.showAndWait();
        editor.dispose();
        return confirmed[0] ? Optional.of(target.rig()) : Optional.empty();
    }

    /** The content of the editor window. */
    static final class Editor extends StackPane {
        private final PedalboardView board;
        private final AmpPanel amp;
        private final CabinetPanel cabinet;

        /**
         * @param window owner for file choosers and messages
         * @param close  called with true for "apply", false for "cancel"
         */
        Editor(AppContext context, DetachedRigTarget target, String title, java.util.function.Supplier<Window> window, java.util.function.Consumer<Boolean> close) {
            ObjectProperty<String> selection = new SimpleObjectProperty<>();
            PresetService presets = context.find(PresetService.class).orElse(null);
            RigService live = context.find(RigService.class).orElse(null);
            Label message = Controls.caption("");
            message.setWrapText(false);

            PedalBrowser browser = new PedalBrowser(target.description());
            board = new PedalboardView(target, null, selection, browser, text -> show(message, text, true));
            amp = new AmpPanel(target, null, selection);
            cabinet = new CabinetPanel(target, selection, new CabinetPanel.Services(window,
                    presets != null ? presets.impulseResponses() : new com.bybobylab.presets.ImpulseResponseStore(context.paths().impulseResponses()),
                    context.engine(), context.executors().io(), (text, error) -> show(message, text, error), () -> ""));

            Label heading = Controls.title(title);
            Label chain = Controls.caption("");
            chain.setWrapText(false);
            chain.setMinWidth(0);
            HBox.setHgrow(chain, Priority.ALWAYS);
            Button undo = Controls.iconButton(PresetBar.ICON_UNDO, "Undo (Ctrl+Z)"), redo = Controls.iconButton(PresetBar.ICON_REDO, "Redo (Ctrl+Y)");
            undo.setOnAction(e -> target.undo());
            redo.setOnAction(e -> target.redo());
            MenuButton from = new MenuButton("Start from");
            from.setGraphic(Icons.of(Icons.PRESETS, 14));
            from.setFocusTraversable(false);
            if (live != null) {
                MenuItem current = new MenuItem("The live guitar rig" + (live.currentName().isEmpty() ? "" : "  (" + live.currentName() + ")"));
                current.setOnAction(e -> target.replace(live.current()));
                from.getItems().add(current);
            }
            MenuItem empty = new MenuItem("An empty rig");
            empty.setOnAction(e -> target.replace(RigModel.defaultRig(target.description())));
            from.getItems().add(empty);
            if (presets != null) {
                Map<String, Menu> groups = new LinkedHashMap<>();
                for (Preset p : presets.all()) {
                    MenuItem item = new MenuItem(p.name());
                    item.setOnAction(e -> target.replace(p.rig()));
                    groups.computeIfAbsent(p.category().isEmpty() ? "Other" : p.category(), Menu::new).getItems().add(item);
                }
                from.getItems().add(new javafx.scene.control.SeparatorMenuItem());
                from.getItems().addAll(groups.values());
            }
            HBox header = new HBox(10, heading, chain, from, undo, redo);
            header.setAlignment(Pos.CENTER_LEFT);

            HBox.setHgrow(amp, Priority.ALWAYS);
            cabinet.setMinWidth(410);
            cabinet.setPrefWidth(430);
            HBox lower = new HBox(10, amp, cabinet);

            Label note = Controls.caption("This rig belongs to the track or tone being edited. The live guitar rig is not changed.");
            note.setWrapText(false);
            Button cancel = new Button("Cancel");
            cancel.setCancelButton(true);
            cancel.setOnAction(e -> close.accept(false));
            Button apply = Controls.primaryButton("Apply", Icons.CHECK);
            apply.setDefaultButton(true);
            apply.setOnAction(e -> close.accept(true));
            HBox footer = new HBox(10, Icons.of(Icons.INFO, 14), note, message, Controls.spacer(), cancel, apply);
            footer.setAlignment(Pos.CENTER_LEFT);

            VBox page = new VBox(10, header, board, lower, footer);
            page.getStyleClass().add("guitar-page");
            VBox.setVgrow(board, Priority.ALWAYS);
            getChildren().addAll(page, browser);
            getStyleClass().addAll("workspace", "guitar-workspace", "rig-editor");

            Runnable refresh = () -> Fx.run(() -> {
                chain.setText(RigSummary.chain(target.rig(), target.description()));
                undo.setDisable(!target.canUndo());
                redo.setDisable(!target.canRedo());
            });
            target.addChangeListener(refresh);
            refresh.run();
        }

        void dispose() {
            board.dispose();
            amp.dispose();
            cabinet.dispose();
        }

        private static void show(Label label, String text, boolean error) {
            label.setText(text);
            label.getStyleClass().removeAll("text-danger", "text-ok");
            label.getStyleClass().add(error ? "text-danger" : "text-ok");
        }
    }

    /** Asks whether the edits made in the editor may be thrown away. */
    private static boolean confirmDiscard(Window owner) {
        return Dialogs.confirm(owner, "Discard changes", "Close the editor without applying the changes to the rig?", "Discard");
    }
}
