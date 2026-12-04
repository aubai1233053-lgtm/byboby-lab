package com.bybobylab.ui;

import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyStringProperty;

/**
 * Connects the bottom transport bar to whatever the active workspace plays: the music player
 * (MUSIC, GUITAR, PRACTICE) or the multitrack session (RECORDING). Properties are read on the JavaFX
 * thread and updated by the implementation from the shared {@link com.bybobylab.ui.util.UiClock}.
 */
public interface TransportController {
    void play();

    void pause();

    void stop();

    void previous();

    void next();

    /** Toggles recording. Only called when {@link #canRecord()} is true. */
    void toggleRecord();

    void seek(double seconds);

    boolean canRecord();

    /** Whether previous / next are meaningful (a queue exists). */
    default boolean canSkip() { return true; }

    ReadOnlyBooleanProperty playingProperty();

    ReadOnlyBooleanProperty recordingProperty();

    ReadOnlyDoubleProperty positionProperty();

    /** Total length in seconds; 0 when unknown. */
    ReadOnlyDoubleProperty durationProperty();

    /** One line describing what is loaded ("Artist - Title", project name). */
    ReadOnlyStringProperty titleProperty();
}
