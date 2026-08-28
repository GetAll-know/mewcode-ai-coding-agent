package com.codepilot.evolution.job;

import java.time.Instant;

public final class EvolutionJob {
    private final String id;
    private final int maxRetries;
    private EvolutionJobStatus status = EvolutionJobStatus.PENDING;
    private int attempts;
    private String error = "";
    private Instant updatedAt = Instant.now();

    public EvolutionJob(String id, int maxRetries) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("job id is required");
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be non-negative");
        this.id = id;
        this.maxRetries = maxRetries;
    }

    EvolutionJob(EvolutionJobSnapshot snapshot) {
        this(snapshot.id(), snapshot.maxRetries());
        this.status = snapshot.status() == EvolutionJobStatus.RUNNING
                ? EvolutionJobStatus.RETRY_WAIT : snapshot.status();
        this.attempts = snapshot.attempts(); this.error = snapshot.error();
        this.updatedAt = Instant.ofEpochMilli(snapshot.updatedAtMillis());
    }

    public synchronized void start() {
        if (status != EvolutionJobStatus.PENDING && status != EvolutionJobStatus.RETRY_WAIT)
            throw new IllegalStateException("job cannot start from " + status);
        attempts++;
        status = EvolutionJobStatus.RUNNING;
        updatedAt = Instant.now();
    }

    public synchronized void succeed() {
        requireRunning();
        status = EvolutionJobStatus.COMPLETED;
        error = "";
        updatedAt = Instant.now();
    }

    public synchronized void fail(Throwable failure) {
        requireRunning();
        error = com.codepilot.security.SensitiveText.error(failure);
        status = attempts <= maxRetries ? EvolutionJobStatus.RETRY_WAIT : EvolutionJobStatus.FAILED;
        updatedAt = Instant.now();
    }

    private void requireRunning() {
        if (status != EvolutionJobStatus.RUNNING) throw new IllegalStateException("job is not running");
    }

    public String id() { return id; }
    public synchronized EvolutionJobStatus status() { return status; }
    public synchronized int attempts() { return attempts; }
    public synchronized String error() { return error; }
    public synchronized Instant updatedAt() { return updatedAt; }
    public synchronized EvolutionJobSnapshot snapshot() {
        return new EvolutionJobSnapshot(id, maxRetries, status, attempts, error, updatedAt.toEpochMilli());
    }
}
