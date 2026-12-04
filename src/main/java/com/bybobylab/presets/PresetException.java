package com.bybobylab.presets;

/**
 * A preset operation that cannot be carried out; the message is written for the user
 * ("Built-in presets cannot be deleted", "A preset named 'Crunch' already exists", ...).
 */
public final class PresetException extends RuntimeException {
    public PresetException(String message) { super(message); }

    public PresetException(String message, Throwable cause) { super(message, cause); }
}
