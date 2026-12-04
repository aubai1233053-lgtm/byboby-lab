package com.bybobylab.core;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The application's worker threads. Nothing slow runs on the JavaFX application thread:
 * <ul>
 *   <li>{@link #io()} - file scanning, metadata, artwork, imports, exports, project loading</li>
 *   <li>{@link #audioControl()} - one thread that serialises every blocking call into the audio
 *       engine (device open/close, rig and session builds, recording start/stop), preserving order</li>
 *   <li>{@link #database()} - one thread for write-behind persistence</li>
 *   <li>{@link #scheduler()} - periodic work (device monitoring, autosave)</li>
 * </ul>
 */
public final class AppExecutors implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(AppExecutors.class.getName());

    private final ExecutorService io = Executors.newFixedThreadPool(Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2)), factory("bybobylab-io"));
    private final ExecutorService audioControl = Executors.newSingleThreadExecutor(factory("bybobylab-audio-control"));
    private final ExecutorService database = Executors.newSingleThreadExecutor(factory("bybobylab-db"));
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1, factory("bybobylab-scheduler"));

    public ExecutorService io() { return io; }

    public ExecutorService audioControl() { return audioControl; }

    public ExecutorService database() { return database; }

    public ScheduledExecutorService scheduler() { return scheduler; }

    /** Runs a task on the given executor and reports failures instead of swallowing them. */
    public static <T> CompletableFuture<T> submit(ExecutorService executor, Callable<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(task.call());
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "Background task failed", t);
                    future.completeExceptionally(t);
                }
            });
        } catch (RuntimeException rejected) {
            future.completeExceptionally(rejected);
        }
        return future;
    }

    public <T> CompletableFuture<T> onIo(Callable<T> task) { return submit(io, task); }

    public <T> CompletableFuture<T> onAudioControl(Callable<T> task) { return submit(audioControl, task); }

    public CompletableFuture<Void> onAudioControl(Runnable task) {
        return submit(audioControl, () -> {
            task.run();
            return null;
        });
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        io.shutdown();
        audioControl.shutdown();
        database.shutdown();
        try {
            database.awaitTermination(5, TimeUnit.SECONDS);
            audioControl.awaitTermination(5, TimeUnit.SECONDS);
            io.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        io.shutdownNow();
    }

    private static ThreadFactory factory(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((thread, error) -> LOG.log(Level.SEVERE, "Uncaught in " + thread.getName(), error));
            return t;
        };
    }
}
