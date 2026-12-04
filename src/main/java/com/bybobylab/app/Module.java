package com.bybobylab.app;

import com.bybobylab.database.Migration;
import com.bybobylab.ui.Workspace;
import java.util.List;

/**
 * A feature area of the application (library and playback, guitar, recording, ...). A module owns its
 * database tables, creates its services and contributes workspaces to the main window.
 *
 * <p>Lifecycle: {@link #migrations()} are applied, then {@link #start} is called once for every module in
 * declaration order (services may look up services of earlier modules through the context), later
 * {@link #createWorkspaces} is called on the JavaFX thread, and {@link #stop} on shutdown.
 * {@code start} must not touch JavaFX: modules are also started in headless unit tests.
 */
public interface Module {
    String id();

    default List<Migration> migrations() { return List.of(); }

    void start(AppContext context);

    default List<Workspace> createWorkspaces(AppContext context) { return List.of(); }

    default void stop() {}
}
