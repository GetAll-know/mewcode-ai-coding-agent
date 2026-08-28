package com.codepilot.runtime.plugin;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** In-process runtime event bus. Durable session events are introduced separately in M2. */
public final class RuntimeEventBus implements com.codepilot.runtime.spi.HealthCheck {
    private final ConcurrentHashMap<Class<?>, CopyOnWriteArrayList<Consumer<Object>>> listeners =
            new ConcurrentHashMap<>();
    private final AtomicLong deliveryFailures = new AtomicLong();
    private final AtomicReference<String> lastFailure = new AtomicReference<>("");

    public <E> Registration subscribe(Class<E> eventType, Consumer<? super E> listener) {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(listener, "listener");
        Consumer<Object> erased = event -> listener.accept(eventType.cast(event));
        listeners.computeIfAbsent(eventType, ignored -> new CopyOnWriteArrayList<>()).add(erased);
        return Registration.once(() -> {
            CopyOnWriteArrayList<Consumer<Object>> current = listeners.get(eventType);
            if (current == null) return;
            current.remove(erased);
            if (current.isEmpty()) listeners.remove(eventType, current);
        });
    }

    public void publish(Object event) {
        Objects.requireNonNull(event, "event");
        listeners.forEach((type, subscribers) -> {
            if (type.isInstance(event)) {
                for (Consumer<Object> subscriber : subscribers) {
                    try { subscriber.accept(event); }
                    catch (RuntimeException failure) {
                        deliveryFailures.incrementAndGet();
                        lastFailure.set(failure.getClass().getSimpleName());
                    }
                }
            }
        });
    }

    public int listenerCount() {
        return listeners.values().stream().mapToInt(CopyOnWriteArrayList::size).sum();
    }

    public Health health() {
        return new Health(listenerCount(), deliveryFailures.get(), lastFailure.get());
    }

    @Override
    public String id() {
        return "runtime-event-bus";
    }

    @Override
    public com.codepilot.runtime.spi.HealthSnapshot healthSnapshot() {
        var current = health();
        var status = current.deliveryFailures() == 0
                ? com.codepilot.runtime.spi.HealthSnapshot.Status.UP
                : com.codepilot.runtime.spi.HealthSnapshot.Status.DEGRADED;
        return new com.codepilot.runtime.spi.HealthSnapshot(id(), status, current.lastFailureType(),
                java.util.Map.of("listeners", (long) current.listeners(),
                        "deliveryFailures", current.deliveryFailures()));
    }

    public record Health(int listeners, long deliveryFailures, String lastFailureType) { }
}
