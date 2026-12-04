package com.bybobylab.ui.guitar;

import com.bybobylab.guitar.RigService;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetException;
import com.bybobylab.presets.PresetService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Dialogs;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Window;

/** The preset dialogs and the save actions shared by the preset bar and the PRESETS workspace. */
final class PresetDialogs {
    private PresetDialogs() {}

    /** What the user can say about a preset. */
    record Details(String name, String category, String description, List<String> tags) {}

    /**
     * Asks for name, category, description and tags.
     *
     * @param nameEditable false when only the other fields may change
     */
    static Optional<Details> ask(Window owner, String title, String confirm, Details initial, List<String> categories, boolean nameEditable) {
        Dialog<ButtonType> dialog = Dialogs.style(new Dialog<>(), owner);
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        ButtonType ok = new ButtonType(confirm, ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);

        TextField name = new TextField(initial.name());
        name.setPromptText("Preset name");
        name.setPrefColumnCount(28);
        name.setDisable(!nameEditable);
        ComboBox<String> category = new ComboBox<>();
        category.getItems().addAll(categories);
        category.setEditable(true);
        category.setValue(initial.category());
        category.setPromptText("Choose or type a category");
        category.setMaxWidth(Double.MAX_VALUE);
        TextArea description = new TextArea(initial.description());
        description.setPromptText("What is this tone for? (optional)");
        description.setPrefRowCount(3);
        description.setWrapText(true);
        TextField tags = new TextField(String.join(", ", initial.tags()));
        tags.setPromptText("Search keywords, separated by commas (optional)");

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        grid.setPadding(new Insets(14));
        grid.addRow(0, label("Name"), name);
        grid.addRow(1, label("Category"), category);
        grid.addRow(2, label("Description"), description);
        grid.addRow(3, label("Tags"), tags);
        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().lookupButton(ok).disableProperty().bind(name.textProperty().isEmpty());
        Platform.runLater(() -> {
            if (nameEditable) {
                name.requestFocus();
                name.selectAll();
            } else {
                category.requestFocus();
            }
        });
        if (dialog.showAndWait().filter(b -> b == ok).isEmpty()) return Optional.empty();
        List<String> tagList = new ArrayList<>();
        for (String t : tags.getText().split(",")) if (!t.isBlank()) tagList.add(t.trim());
        String chosen = category.getEditor().getText() == null ? "" : category.getEditor().getText().trim();
        return Optional.of(new Details(name.getText().trim(), chosen, description.getText().trim(), tagList));
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("form-label");
        return l;
    }

    /**
     * "Save": stores the live rig in the user preset it belongs to; a rig that belongs to a built-in
     * preset or to none is saved as a new preset instead.
     */
    static void save(RigService rig, PresetService presets, Shell shell) {
        Optional<Preset> current = presets.find(rig.currentPresetId());
        if (current.isEmpty() || current.get().builtIn()) {
            saveAs(rig, presets, shell);
            return;
        }
        try {
            Preset saved = presets.saveRig(current.get().id(), rig.current());
            rig.markSaved(saved.id(), saved.name());
            shell.toast("Saved \"" + saved.name() + "\"", Shell.ToastKind.SUCCESS);
        } catch (PresetException e) {
            Dialogs.error(shell.window(), "The preset could not be saved", e.getMessage());
        }
    }

    /** "Save as": asks for a name and stores the live rig as a new user preset. */
    static void saveAs(RigService rig, PresetService presets, Shell shell) {
        Optional<Preset> current = presets.find(rig.currentPresetId());
        String base = rig.currentName().isEmpty() ? "My preset" : rig.currentName();
        Details initial = new Details(presets.uniqueName(current.map(Preset::builtIn).orElse(false) ? "My " + base : base),
                current.map(Preset::category).orElse(""), current.filter(p -> !p.builtIn()).map(Preset::description).orElse(""),
                current.map(Preset::tags).orElse(List.of()));
        while (true) {
            Optional<Details> details = ask(shell.window(), "Save preset as", "Save", initial, presets.categories(), true);
            if (details.isEmpty()) return;
            try {
                Details d = details.get();
                Preset created = presets.create(d.name(), d.category(), d.description(), d.tags(), rig.current());
                rig.markSaved(created.id(), created.name());
                shell.toast("Saved as \"" + created.name() + "\"", Shell.ToastKind.SUCCESS);
                return;
            } catch (PresetException e) {
                Dialogs.error(shell.window(), "The preset could not be saved", e.getMessage());
                initial = details.get();  // ask again, keeping what was typed
            }
        }
    }
}
