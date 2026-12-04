package com.bybobylab.app;

import javafx.application.Application;

/**
 * Entry point. Kept separate from the {@link BybobyLabApp} JavaFX class so that the application starts from
 * a plain class path (java -cp ... com.bybobylab.app.Launcher), from the jar manifest and from jpackage.
 *
 * <p>Options:
 * <pre>
 *   --screenshots=DIR    render every workspace to DIR as PNG files and exit (used for verification)
 *   -Dbybobylab.home=DIR    keep the database and caches in DIR instead of %APPDATA%\Byboby-lab
 *   -Dbybobylab.noAudio=true   start without the audio engine
 * </pre>
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        Application.launch(BybobyLabApp.class, args);
    }
}
