package com.codepilot.memory.v2;

import com.codepilot.memory.v2.job.*;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.spi.HealthCheck;
import com.codepilot.runtime.spi.HealthSnapshot;
import com.codepilot.session.event.SessionEnded;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Owns durable extraction scheduling and bounded shutdown for one Profile. */
public final class MemoryWorkerRuntime implements AutoCloseable, HealthCheck {
    private final MemoryExtractionJobStore jobs;
    private final MemoryExtractionWorker worker;
    private final ExtractionJobMetadata metadata;
    private final int maxRetries;
    private final Duration retryBackoff;
    private final RuntimeEventBus events;
    private final ScheduledThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<String> lastFailure = new AtomicReference<>("");

    public MemoryWorkerRuntime(MemoryExtractionJobStore jobs, MemoryExtractionWorker worker,
                               ExtractionJobMetadata metadata, int maxRetries,
                               Duration retryBackoff, int workerCount, RuntimeEventBus events) {
        this.jobs = java.util.Objects.requireNonNull(jobs, "jobs");
        this.worker = java.util.Objects.requireNonNull(worker, "worker");
        this.metadata = java.util.Objects.requireNonNull(metadata, "metadata");
        if (maxRetries < 0 || workerCount <= 0) throw new IllegalArgumentException("invalid worker limits");
        this.maxRetries = maxRetries;
        this.retryBackoff = java.util.Objects.requireNonNull(retryBackoff, "retryBackoff");
        this.events = java.util.Objects.requireNonNull(events, "events");
        var threadIndex = new java.util.concurrent.atomic.AtomicInteger();
        this.executor = new ScheduledThreadPoolExecutor(workerCount, runnable -> {
            Thread thread = new Thread(runnable, "memory-v2-worker-" + threadIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.executor.setRemoveOnCancelPolicy(true);
    }

    public void start() { poke(); }

    public ExtractionJob enqueue(SessionEnded ended) throws Exception {
        if (closed.get()) throw new IllegalStateException("memory worker is closed");
        ExtractionJob job = jobs.create(ended.sessionId(), metadata, maxRetries);
        publish(ended.sessionId(), "queue", "enqueued", "");
        poke();
        return job;
    }

    public void poke() {
        if (!closed.get()) executor.execute(this::drainOne);
    }

    private void drainOne() {
        if (closed.get()) return;
        try {
            var processed = worker.processNext();
            if (processed.isEmpty()) return;
            ExtractionJob job = processed.get();
            publish(job.sessionId(), "worker", job.status().name().toLowerCase(java.util.Locale.ROOT),
                    job.errorCode());
            if (job.status() == ExtractionJobStatus.RETRY_WAIT) {
                executor.schedule(this::drainOne, Math.max(1, retryBackoff.toMillis()), TimeUnit.MILLISECONDS);
            } else {
                executor.execute(this::drainOne);
            }
        } catch (Exception failure) {
            lastFailure.set(failure.getClass().getSimpleName());
            publish("", "worker", "failed", lastFailure.get());
        }
    }

    private void publish(String sessionId, String phase, String status, String code) {
        events.publish(new MemoryRuntimeEvent(System.currentTimeMillis(), sessionId, phase, status, code));
    }

    @Override public String id() { return "memory-v2-worker"; }

    public boolean isClosed() { return closed.get(); }

    @Override public HealthSnapshot healthSnapshot() {
        long queued = jobs.statuses().stream().filter(job -> job.status() == ExtractionJobStatus.PENDING
                || job.status() == ExtractionJobStatus.RETRY_WAIT).count();
        long dead = jobs.statuses().stream().filter(job -> job.status() == ExtractionJobStatus.DEAD_LETTER).count();
        HealthSnapshot.Status status = lastFailure.get().isBlank() && dead == 0
                ? HealthSnapshot.Status.UP : HealthSnapshot.Status.DEGRADED;
        return new HealthSnapshot(id(), status, lastFailure.get(), Map.of("queued", queued, "deadLetters", dead));
    }

    @Override public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            executor.shutdownNow();
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("memory worker did not stop");
            }
        }
    }
}
