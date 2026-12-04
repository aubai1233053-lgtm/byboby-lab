package com.bybobylab.guitar;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.guitar.model.RigModel;

/**
 * A {@link RigTarget} that edits a rig model and nothing else: no audio engine is involved and the live
 * guitar rig is never touched. Used by the rig editor dialog for track effects and re-amping tones.
 */
public final class DetachedRigTarget extends AbstractRigTarget {

    /** Starts from a copy of {@code initial} (null = a default rig); {@code initial} itself is never modified. */
    public DetachedRigTarget(EngineDescription description, RigModel initial) { super(description, initial); }

    /** Exchanges the whole rig, for example for a preset. Can be undone. */
    public void replace(RigModel next) {
        synchronized (lock) {
            remember(null);
            replaceLocked(next);
        }
        fireChanged();
    }
}
