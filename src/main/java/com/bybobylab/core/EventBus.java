package com.bybobylab.core;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Minimal type-keyed publish/subscribe used for loose coupling between modules.
 * Handlers run synchronously on the publishing thread; UI handlers must hop to the JavaFX thread
 * themselves (see {@code com.bybobylab.ui.util.Fx#onFx}).
 */
public final class EventBus {
    private static final Logger LOG = Logger.getLogger(EventBus.class.getName());
    private final Map<Class<?>, List<Consumer<Object>>> handlers = new ConcurrentHashMap<>();

    /** Subscribes to events of exactly the given type. Run the returned handle to unsubscribe. */
    public <T> Runnable subscribe(Class<T> type, Consumer<? super T> handler) {
        Consumer<Object> wrapped = event -> handler.accept(type.cast(event));
        handlers.computeIfAbsent(type, k -> new CopyOnWriteArrayList<>()).add(wrapped);
        return () -> {
            List<Consumer<Object>> list = handlers.get(type);
            if (list != null) list.remove(wrapped);
        };
    }

    public void publish(Object event) {
        List<Consumer<Object>> list = handlers.get(event.getClass());
        if (list == null) return;
        for (Consumer<Object> handler : list) {
            try {
                handler.accept(event);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Event handler failed for " + event.getClass().getSimpleName(), e);
            }
        }
    }
}
