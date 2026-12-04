package com.bybobylab.timeline;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * A bounded undo / redo history of snapshots. Each entry holds the state <em>before</em> an edit together
 * with the edit's name; undoing swaps it with the present state, so the same entry serves redo.
 *
 * @param <T> the snapshot type
 */
public final class UndoHistory<T> {
    private record Entry<T>(String label, T state) {}

    private final Deque<Entry<T>> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final int limit;

    public UndoHistory(int limit) { this.limit = Math.max(1, limit); }

    /** Records the state before an edit. Anything that could have been redone is forgotten; the oldest entry is dropped when the history is full. */
    public void push(String label, T before) {
        undo.push(new Entry<>(label == null ? "" : label, before));
        while (undo.size() > limit) undo.removeLast();
        redo.clear();
    }

    public boolean canUndo() { return !undo.isEmpty(); }

    public boolean canRedo() { return !redo.isEmpty(); }

    /** Name of the edit that {@link #undo} would revert ("" if none). */
    public String undoLabel() { return undo.isEmpty() ? "" : undo.peek().label(); }

    public String redoLabel() { return redo.isEmpty() ? "" : redo.peek().label(); }

    public int undoDepth() { return undo.size(); }

    public int redoDepth() { return redo.size(); }

    /** Returns the state to go back to and keeps {@code current} for redo; null when there is nothing to undo. */
    public T undo(T current) {
        if (undo.isEmpty()) return null;
        Entry<T> e = undo.pop();
        redo.push(new Entry<>(e.label(), current));
        return e.state();
    }

    /** Returns the state to go forward to and keeps {@code current} for undo; null when there is nothing to redo. */
    public T redo(T current) {
        if (redo.isEmpty()) return null;
        Entry<T> e = redo.pop();
        undo.push(new Entry<>(e.label(), current));
        return e.state();
    }

    public void clear() {
        undo.clear();
        redo.clear();
    }
}
