package com.bybobylab.guitar;

import com.bybobylab.guitar.model.RigModel;
import java.util.Optional;
import javafx.stage.Window;

/**
 * Opens the pedalboard / amplifier / cabinet editor on a rig that is not the live guitar rig - used by
 * the recording workspace for track effects and for choosing a re-amping tone. Registered in the
 * application context by the guitar module's user interface (in {@code createWorkspaces}).
 */
public interface RigEditor {
    /**
     * Shows a modal editor (JavaFX thread). Returns the edited rig when the user confirms, empty on cancel.
     * {@code initial} is not modified.
     */
    Optional<RigModel> edit(Window owner, String title, RigModel initial);
}
