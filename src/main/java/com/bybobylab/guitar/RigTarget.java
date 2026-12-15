package com.bybobylab.guitar;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.guitar.model.RigModel;
import java.util.function.Consumer;

/**
 * Something a pedalboard / amplifier / cabinet editor can edit: either the live guitar rig
 * ({@link RigService}, every edit is heard immediately) or a rig that is only a model
 * ({@link DetachedRigTarget}, used for track effects and re-amping tones).
 *
 * <p>The user-interface components are written against this interface only, so the same board works in
 * the GUITAR workspace and in the rig editor dialog. All methods are thread-safe; change listeners are
 * called on the thread that made the change.
 *
 * <p>Pedal positions are given per section: {@code post == false} is the section in front of the
 * amplifier, {@code post == true} the one after the cabinet, and {@code sectionIndex} counts within that
 * section (a negative or too large index means "at the end").
 */
public interface RigTarget {
    EngineDescription description();

    /** A private copy of the rig as it is now. Pre-amp pedals come first in {@code pedals}, then post-amp pedals. */
    RigModel rig();

    /** True when edits are sent to the audio engine as they happen. */
    boolean isLive();

    /** Index of the pedal's slot in the engine (for activity meters), or -1 when not live or unknown. */
    int engineSlotOf(String pedalId);

    // ------------------------------------------------------------------ pedals
    /**
     * Adds a pedal with default settings.
     *
     * @return the id of the new pedal, or null when the board is full
     * @throws IllegalArgumentException for an effect type the engine does not have
     */
    String addPedal(String type, boolean post, int sectionIndex);

    /** Adds a pedal where that kind of effect usually goes: time-based effects after the amplifier, everything else in front. */
    default String addPedal(String type) {
        boolean post = "Time".equals(description().effect(type).map(EffectDesc::category).orElse(""));
        return addPedal(type, post, -1);
    }

    /** True when VST3 plugins can be added (only the live rig runs them). */
    default boolean supportsPlugins() { return false; }

    /**
     * Adds a VST3 plugin as a pedal, with its default settings.
     *
     * @return the id of the new pedal, or null when the board is full or plugins are not supported here
     */
    default String addPluginPedal(RigModel.PluginRef plugin, boolean post, int sectionIndex) { return null; }

    /** Opens the plugin's own window for a plugin pedal. Problems are reported to the target's notice listeners. */
    default void openPluginWindow(String pedalId) {}

    /** Why the plugin of a plugin pedal is not running (it crashed the program, is not installed, ...), or "" when it runs. */
    default String pluginProblem(String pedalId) { return ""; }

    /** Tries to start the plugin of a plugin pedal again (also one that was switched off after a crash). */
    default void retryPlugin(String pedalId) {}

    /** Inserts a copy of a pedal right after it; returns the id of the copy, or null. */
    String duplicatePedal(String pedalId);

    void removePedal(String pedalId);

    /** Moves a pedal within its section or to the other one. */
    void movePedal(String pedalId, boolean post, int sectionIndex);

    void setPedalEnabled(String pedalId, boolean enabled);

    void setPedalParam(String pedalId, String paramId, float value);

    /** Returns every parameter of a pedal to its default. */
    void resetPedal(String pedalId);

    // ------------------------------------------------------------------ amplifier
    void setAmpEnabled(boolean enabled);

    void setAmpModel(String modelId);

    void setAmpParam(String paramId, float value);

    // ------------------------------------------------------------------ cabinet
    /**
     * Changes the cabinet. {@code edit} receives a copy of the cabinet settings to modify; values are
     * clamped afterwards and unknown model / microphone ids are ignored.
     *
     * @param what short name of what is being changed ("level", "micPosition"); consecutive changes of
     *             the same thing form one undo step. Null makes every call its own step.
     */
    void editCabinet(String what, Consumer<RigModel.Cabinet> edit);

    // ------------------------------------------------------------------ history
    boolean canUndo();

    boolean canRedo();

    void undo();

    void redo();

    /** Called after every change of the rig or of anything else the target exposes. Run the returned handle to unsubscribe. */
    Runnable addChangeListener(Runnable listener);
}
