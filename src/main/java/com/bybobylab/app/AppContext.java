package com.bybobylab.app;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.NativeAudioEngine;
import com.bybobylab.audio.NativeLibrary;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import com.bybobylab.settings.SettingsService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Composition root and service registry. Core services are fields; module services are registered by
 * type during {@link Module#start} and looked up with {@link #get}. Classes receive what they need through
 * their constructors - only module entry points and workspaces talk to the context itself.
 */
public final class AppContext implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(AppContext.class.getName());

    private final AppPaths paths;
    private final AppExecutors executors;
    private final EventBus events = new EventBus();
    private final Database database;
    private final SettingsService settings;
    private final AudioEngine engine;
    private final AudioDeviceService devices;
    private final List<Module> modules;
    private final Map<Class<?>, Object> services = new ConcurrentHashMap<>();
    private boolean closed;

    private AppContext(AppPaths paths, Database database, AudioEngine engine, List<Module> modules, boolean synchronousSettings) {
        this.paths = paths;
        this.executors = new AppExecutors();
        this.database = database;
        this.engine = engine;
        this.modules = List.copyOf(modules);

        List<Migration> migrations = new ArrayList<>(SettingsService.MIGRATIONS);
        for (Module m : modules) migrations.addAll(m.migrations());
        database.migrate(migrations);

        this.settings = new SettingsService(database, synchronousSettings ? null : executors.database());
        this.devices = new AudioDeviceService(engine, settings, events, executors);
        for (Module m : modules) {
            m.start(this);
            LOG.fine(() -> "Module started: " + m.id());
        }
    }

    /** The real application: data in %APPDATA%\Byboby-lab, native engine if it loads. */
    public static AppContext createDefault(List<Module> modules) {
        AppPaths paths = AppPaths.detect();
        return create(paths, loadEngine(), modules);
    }

    public static AppContext create(AppPaths paths, AudioEngine engine, List<Module> modules) {
        return new AppContext(paths, new Database(paths.database()), engine, modules, false);
    }

    /** Headless context for tests: data under {@code home}, a {@link NullAudioEngine}, synchronous settings. */
    public static AppContext forTests(Path home, List<Module> modules) {
        AppPaths paths = new AppPaths(home);
        return new AppContext(paths, new Database(paths.database()), new NullAudioEngine("test engine"), modules, true);
    }

    public static AudioEngine loadEngine() {
        if (Boolean.getBoolean("bybobylab.noAudio")) return new NullAudioEngine("Audio was disabled with -Dbybobylab.noAudio=true");
        if (NativeLibrary.load()) {
            try {
                return new NativeAudioEngine();
            } catch (RuntimeException | UnsatisfiedLinkError e) {
                LOG.log(Level.SEVERE, "The native audio engine failed to start", e);
                return new NullAudioEngine("The native audio engine failed to start: " + e.getMessage());
            }
        }
        return new NullAudioEngine("The native audio library (bybobylab_audio.dll) could not be loaded. " + NativeLibrary.failureReason());
    }

    /**
     * True when started with {@code -Dbybobylab.demo=true}: modules then fill an empty data folder with a small
     * amount of representative content (generated test tones, a sample project) so that the interface can be
     * checked without real material. Never active in normal use.
     */
    public static boolean demoMode() { return Boolean.getBoolean("bybobylab.demo"); }

    public AppPaths paths() { return paths; }

    public AppExecutors executors() { return executors; }

    public EventBus events() { return events; }

    public Database database() { return database; }

    public SettingsService settings() { return settings; }

    public AudioEngine engine() { return engine; }

    public AudioDeviceService devices() { return devices; }

    public List<Module> modules() { return modules; }

    /** Makes a service available to other modules and to the user interface. */
    public <T> void register(Class<T> type, T service) {
        if (services.putIfAbsent(type, service) != null) throw new IllegalStateException(type.getSimpleName() + " is already registered");
    }

    public <T> T get(Class<T> type) {
        Object s = services.get(type);
        if (s == null) throw new IllegalStateException("No service registered for " + type.getName());
        return type.cast(s);
    }

    public <T> Optional<T> find(Class<T> type) { return Optional.ofNullable(type.cast(services.get(type))); }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (int i = modules.size() - 1; i >= 0; i--) {
            try {
                modules.get(i).stop();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Module " + modules.get(i).id() + " failed to stop cleanly", e);
            }
        }
        devices.close();
        executors.close();  // flushes write-behind persistence before the database goes away
        try {
            engine.close();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Audio engine shutdown failed", e);
        }
        database.close();
    }
}
