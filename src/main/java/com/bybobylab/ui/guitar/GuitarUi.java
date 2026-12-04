package com.bybobylab.ui.guitar;

import com.bybobylab.app.AppContext;
import com.bybobylab.guitar.RigEditor;
import com.bybobylab.guitar.RigService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.Workspace;
import java.util.List;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

/**
 * Entry point of the guitar user interface, called by the guitar module on the JavaFX thread: creates
 * the GUITAR and PRESETS workspaces, registers the {@link RigEditor} for other modules and the keyboard
 * shortcuts.
 */
public final class GuitarUi {
    private GuitarUi() {}

    public static List<Workspace> create(AppContext context) {
        RigService rig = context.get(RigService.class);
        GuitarWorkspace guitar = new GuitarWorkspace(context);
        PresetsWorkspace presets = new PresetsWorkspace(context);
        context.register(RigEditor.class, new RigEditorDialog(context));
        context.find(Shell.class).ifPresent(shell -> registerShortcuts(shell, rig, guitar));
        return List.of(guitar, presets);
    }

    /**
     * The shortcuts act on the live rig, so they work from every workspace (stepping through presets or
     * comparing A and B while practising). Function keys are used because they also work while a text
     * field has the focus and do not collide with typing; all of them can be rebound in Settings.
     */
    private static void registerShortcuts(Shell shell, RigService rig, GuitarWorkspace guitar) {
        shell.registerShortcut("guitar.presetPrevious", "Guitar: previous preset", new KeyCodeCombination(KeyCode.F5), () -> {
            if (rig.previousPreset()) shell.toast("Preset: " + rig.currentName(), Shell.ToastKind.INFO);
        });
        shell.registerShortcut("guitar.presetNext", "Guitar: next preset", new KeyCodeCombination(KeyCode.F6), () -> {
            if (rig.nextPreset()) shell.toast("Preset: " + rig.currentName(), Shell.ToastKind.INFO);
        });
        shell.registerShortcut("guitar.compare", "Guitar: switch between rig A and B", new KeyCodeCombination(KeyCode.F7), () -> {
            rig.toggleSlot();
            String name = rig.currentName();
            shell.toast("Rig " + rig.activeSlot() + (name.isEmpty() ? "" : ": " + name), Shell.ToastKind.INFO);
        });
        shell.registerShortcut("guitar.bypassPedal", "Guitar: selected pedal on / off", new KeyCodeCombination(KeyCode.F8), () -> {
            if (!guitar.toggleSelectedPedal()) shell.toast("Select a pedal in the GUITAR workspace first.", Shell.ToastKind.INFO);
        });
        shell.registerShortcut("guitar.undo", "Guitar: undo rig edit", new KeyCodeCombination(KeyCode.Z, KeyCombination.CONTROL_DOWN), () -> {
            if (rig.canUndo()) rig.undo();
        });
        shell.registerShortcut("guitar.redo", "Guitar: redo rig edit", new KeyCodeCombination(KeyCode.Y, KeyCombination.CONTROL_DOWN), () -> {
            if (rig.canRedo()) rig.redo();
        });
    }
}
