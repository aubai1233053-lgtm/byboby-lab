package com.bybobylab.app;

import java.util.ArrayList;
import java.util.List;

/**
 * The feature modules of the application, in start order (later modules may use services of earlier
 * ones). Modules are named rather than referenced so that each one can be built, tested and launched
 * on its own during development ({@code --modules=com.bybobylab.guitar.GuitarModule}).
 */
public final class Modules {
    private Modules() {}

    private static final String[] ALL = {
        "com.bybobylab.library.LibraryModule",      // music library, playback, equalizer -> MUSIC
        "com.bybobylab.guitar.GuitarModule",        // rig, presets, pedalboard -> GUITAR, PRESETS
        "com.bybobylab.recording.RecordingModule",  // projects, timeline, mixer, export -> RECORDING, PROJECTS
        "com.bybobylab.practice.PracticeModule",    // backing track + guitar + takes -> PRACTICE
    };

    public static List<Module> all() { return load(ALL); }

    /** Instantiates the given module classes (comma separated), keeping the canonical order. */
    public static List<Module> named(String classNames) {
        List<String> wanted = new ArrayList<>();
        for (String n : classNames.split(",")) if (!n.isBlank()) wanted.add(n.trim());
        List<String> ordered = new ArrayList<>();
        for (String known : ALL) if (wanted.remove(known)) ordered.add(known);
        ordered.addAll(wanted);
        return load(ordered.toArray(new String[0]));
    }

    private static List<Module> load(String[] classNames) {
        List<Module> modules = new ArrayList<>();
        for (String name : classNames) {
            try {
                modules.add((Module) Class.forName(name).getDeclaredConstructor().newInstance());
            } catch (ReflectiveOperationException | ClassCastException e) {
                throw new IllegalStateException("Module " + name + " could not be loaded", e);
            }
        }
        return modules;
    }
}
