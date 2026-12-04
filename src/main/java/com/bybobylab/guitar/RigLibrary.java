package com.bybobylab.guitar;

import com.bybobylab.guitar.model.RigModel;
import java.util.List;
import java.util.Optional;

/**
 * What other modules may know about the guitar module's rigs: the saved presets and the rig currently
 * loaded in the GUITAR workspace. Registered in the application context by the guitar module; used by
 * recording (track effects, re-amping) and practice.
 */
public interface RigLibrary {
    /** A preset as other modules see it. {@code rig} is a private copy. */
    record NamedRig(String id, String name, String category, boolean builtIn, RigModel rig) {}

    /** Every preset, built-in ones first. */
    List<NamedRig> presets();

    Optional<NamedRig> find(String id);

    /** A copy of the rig that is live in the GUITAR workspace right now. */
    RigModel currentRig();

    /** Name of the preset the live rig was loaded from ("" if none). */
    String currentRigName();
}
