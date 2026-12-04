package com.bybobylab.library;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A running (or finished) library import: scanning folders, reading metadata and storing tracks on a worker
 * thread. Progress is reported to the consumer given to {@link LibraryService#startImport}; the outcome
 * arrives through {@link #future()}.
 */
public final class ImportJob {

    /** What the import is doing right now. */
    public enum Phase { SCANNING, READING, FINISHED }

    /**
     * A progress report.
     *
     * @param phase   SCANNING while folders are searched (total unknown), READING while files are processed
     * @param done    files processed so far (files found so far while scanning)
     * @param total   files to process; 0 while scanning
     * @param current name of the file being read, "" otherwise
     */
    public record Progress(Phase phase, int done, int total, String current) {
        /** Completed fraction 0..1, or -1 while the total is unknown. */
        public double fraction() { return phase == Phase.SCANNING || total <= 0 ? -1 : Math.min(1.0, (double) done / total); }
    }

    /**
     * The outcome of an import.
     *
     * @param added     files that were new to the library
     * @param updated   files already in the library whose metadata was read again because the file changed
     * @param unchanged files already in the library and not modified since
     * @param failed    files that could not be read as audio
     * @param cancelled true when the import was cancelled before all files were processed (what was done is kept)
     * @param errors    one message per failed or rejected file
     * @param trackIds  ids of the added and updated tracks, in processing order
     */
    public record Result(int added, int updated, int unchanged, int failed, boolean cancelled, List<String> errors, List<Long> trackIds) {
        public Result {
            errors = List.copyOf(errors);
            trackIds = List.copyOf(trackIds);
        }

        public int processed() { return added + updated + unchanged + failed; }

        /** "12 added, 3 updated, 1 failed" style summary for a status message. */
        public String summary() {
            StringBuilder b = new StringBuilder();
            b.append(added).append(added == 1 ? " track added" : " tracks added");
            if (updated > 0) b.append(", ").append(updated).append(" updated");
            if (unchanged > 0) b.append(", ").append(unchanged).append(" already in the library");
            if (failed > 0) b.append(", ").append(failed).append(" could not be read");
            if (cancelled) b.append(" (cancelled)");
            return b.toString();
        }
    }

    private final CompletableFuture<Result> future = new CompletableFuture<>();
    private volatile boolean cancelled;

    ImportJob() {}

    /** Completes with the result, also after a cancellation; fails only on an unexpected error. */
    public CompletableFuture<Result> future() { return future; }

    /** Asks the import to stop after the file it is working on. Tracks imported so far stay in the library. */
    public void cancel() { cancelled = true; }

    public boolean isCancelled() { return cancelled; }

    public boolean isDone() { return future.isDone(); }
}
