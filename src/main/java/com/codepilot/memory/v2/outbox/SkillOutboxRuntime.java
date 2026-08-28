package com.codepilot.memory.v2.outbox;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Lifecycle-owned low-frequency dispatcher for the durable Skill handoff Outbox. */
public final class SkillOutboxRuntime implements AutoCloseable {
    private final SkillOutboxDispatcher dispatcher;
    private final ProcedureCandidateDelivery delivery;
    private final ScheduledExecutorService executor;
    private final Duration idleDelay;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<String> lastFailure = new AtomicReference<>("");

    public SkillOutboxRuntime(PersistentSkillOutbox outbox, ProcedureCandidateDelivery delivery,
                              Duration lease, Duration retryBackoff, Duration idleDelay) {
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.dispatcher = new SkillOutboxDispatcher(outbox, delivery, lease, retryBackoff);
        if (idleDelay == null || idleDelay.isZero() || idleDelay.isNegative()) {
            throw new IllegalArgumentException("idleDelay must be positive");
        }
        this.idleDelay = idleDelay;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "memory-skill-outbox");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start() {
        if (closed.get()) throw new IllegalStateException("Skill Outbox runtime is closed");
        if (!started.compareAndSet(false, true)) return;
        executor.scheduleWithFixedDelay(this::dispatchSafely, 0,
                idleDelay.toMillis(), TimeUnit.MILLISECONDS);
    }

    public Optional<SkillOutboxEntry> dispatchNow() throws Exception {
        if (closed.get()) throw new IllegalStateException("Skill Outbox runtime is closed");
        return dispatcher.deliverNext(delivery.deliveryEnabled());
    }

    public Optional<SourceRetractionEntry> dispatchSourceRetractionNow() throws Exception {
        if (closed.get()) throw new IllegalStateException("Skill Outbox runtime is closed");
        return dispatcher.deliverNextSourceRetraction(delivery.deliveryEnabled());
    }

    public boolean isClosed() { return closed.get(); }
    public String lastFailure() { return lastFailure.get(); }

    private void dispatchSafely() {
        if (closed.get()) return;
        try {
            boolean enabled = delivery.deliveryEnabled();
            dispatcher.deliverNextSourceRetraction(enabled);
            dispatcher.deliverNext(enabled);
            lastFailure.set("");
        } catch (Exception failure) {
            lastFailure.set(failure.getClass().getSimpleName());
        }
    }

    @Override
    public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdownNow();
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Skill Outbox dispatcher did not stop");
        }
    }
}
