package com.codepilot.evolution.job;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Runtime control plane for durable distillation workers. Pausing never mutates queued jobs. */
public final class DistillationWorkerControl implements com.codepilot.runtime.spi.HealthCheck {
    private final boolean enabled;
    private final int configuredWorkers;
    private final AtomicBoolean paused = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicInteger liveWorkers = new AtomicInteger();
    private final AtomicInteger activeJobs = new AtomicInteger();
    private final AtomicLong lastClaimAtMillis = new AtomicLong();
    private final AtomicReference<String> lastFailure = new AtomicReference<>("");

    public DistillationWorkerControl(boolean enabled, int configuredWorkers) {
        this.enabled = enabled;
        this.configuredWorkers = configuredWorkers;
    }

    public void pause() {
        requireEnabled();
        paused.set(true);
    }

    public void resume() {
        requireEnabled();
        paused.set(false);
    }

    public Health health() {
        return new Health(enabled, paused.get(), stopping.get(), configuredWorkers,
                liveWorkers.get(), activeJobs.get(), lastClaimAtMillis.get(), lastFailure.get());
    }

    @Override
    public String id() {
        return "distillation-worker";
    }

    @Override
    public com.codepilot.runtime.spi.HealthSnapshot healthSnapshot() {
        var current = health();
        com.codepilot.runtime.spi.HealthSnapshot.Status status;
        if (!current.enabled()) status = com.codepilot.runtime.spi.HealthSnapshot.Status.DISABLED;
        else if (current.stopping() || current.liveWorkers() < current.configuredWorkers()) {
            status = com.codepilot.runtime.spi.HealthSnapshot.Status.DOWN;
        } else if (current.paused() || !current.lastFailure().isEmpty()) {
            status = com.codepilot.runtime.spi.HealthSnapshot.Status.DEGRADED;
        } else status = com.codepilot.runtime.spi.HealthSnapshot.Status.UP;
        return new com.codepilot.runtime.spi.HealthSnapshot(id(), status,
                safeFailureType(current.lastFailure()), java.util.Map.of(
                "configuredWorkers", (long) current.configuredWorkers(),
                "liveWorkers", (long) current.liveWorkers(),
                "activeJobs", (long) current.activeJobs(),
                "lastClaimAtMillis", current.lastClaimAtMillis()));
    }

    private static String safeFailureType(String value) {
        if (value == null || value.isBlank()) return "";
        int separator = Math.max(value.lastIndexOf('.'), value.lastIndexOf('$'));
        String candidate = separator >= 0 ? value.substring(separator + 1) : value;
        return candidate.matches("[A-Za-z0-9_-]+") ? candidate : "RuntimeFailure";
    }

    boolean paused() { return paused.get(); }
    void workerStarted() { liveWorkers.incrementAndGet(); }
    void workerStopped() { liveWorkers.decrementAndGet(); }
    void jobStarted() { activeJobs.incrementAndGet(); lastClaimAtMillis.set(System.currentTimeMillis()); }
    void jobFinished() { activeJobs.decrementAndGet(); }
    void failure(String value) { lastFailure.set(value == null ? "" : value); }
    void stopping() { stopping.set(true); }

    private void requireEnabled() {
        if (!enabled) throw new IllegalStateException("distillation workers are disabled by configuration");
        if (stopping.get()) throw new IllegalStateException("distillation workers are stopping");
    }

    public record Health(boolean enabled, boolean paused, boolean stopping,
                         int configuredWorkers, int liveWorkers, int activeJobs,
                         long lastClaimAtMillis, String lastFailure) { }
}
