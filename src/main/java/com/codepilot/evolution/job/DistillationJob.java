package com.codepilot.evolution.job;

import java.time.Instant;

/** Durable unit of work; the idempotency key is unique within a store. */
public record DistillationJob(String id, String sessionId, String idempotencyKey,
                              DistillationJobStatus status, int attempts, int maxRetries,
                              long leaseUntilMillis, String error, long updatedAtMillis) {
    public DistillationJob {
        if (id == null || id.isBlank() || sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("job and session ids are required");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw new IllegalArgumentException("idempotency key is required");
        if (maxRetries < 0 || attempts < 0) throw new IllegalArgumentException("retry counts must be non-negative");
        status = status == null ? DistillationJobStatus.PENDING : status;
        error = error == null ? "" : error;
    }
    public static DistillationJob pending(String id, String sessionId, String key, int maxRetries) {
        return pending(id, sessionId, key, maxRetries, Instant.now().toEpochMilli());
    }
    public static DistillationJob pending(String id, String sessionId, String key, int maxRetries, long nowMillis) {
        return new DistillationJob(id, sessionId, key, DistillationJobStatus.PENDING, 0, maxRetries, 0, "", nowMillis);
    }
    public boolean leaseExpired(long now) { return status == DistillationJobStatus.RUNNING && leaseUntilMillis > 0 && leaseUntilMillis <= now; }
}
