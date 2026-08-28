package com.codepilot.memory.v2.job;

import java.util.Objects;

/** Durable state of one session extraction. Error fields contain codes, never raw model output. */
public record ExtractionJob(
        String id,
        String sessionId,
        String idempotencyKey,
        ExtractionJobMetadata metadata,
        ExtractionJobStatus status,
        int attempts,
        int maxRetries,
        String leaseToken,
        long leaseUntilMillis,
        String validationResult,
        String errorCode,
        long commitSequence,
        long updatedAtMillis) {
    public ExtractionJob {
        id = required(id, "id");
        sessionId = required(sessionId, "sessionId");
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        metadata = Objects.requireNonNull(metadata, "metadata");
        status = status == null ? ExtractionJobStatus.PENDING : status;
        if (attempts < 0 || maxRetries < 0) throw new IllegalArgumentException("retry counts must be non-negative");
        leaseToken = leaseToken == null ? "" : leaseToken;
        if (status == ExtractionJobStatus.RUNNING && leaseToken.isBlank()) {
            throw new IllegalArgumentException("running jobs require a lease token");
        }
        if (status != ExtractionJobStatus.RUNNING && !leaseToken.isBlank()) {
            throw new IllegalArgumentException("only running jobs may retain a lease token");
        }
        validationResult = validationResult == null ? "not-run" : validationResult;
        errorCode = errorCode == null ? "" : errorCode;
        if (commitSequence < 0) throw new IllegalArgumentException("commitSequence must be non-negative");
    }

    public boolean leaseExpired(long nowMillis) {
        return status == ExtractionJobStatus.RUNNING && leaseUntilMillis > 0 && leaseUntilMillis <= nowMillis;
    }

    public static String idempotencyKey(String sessionId, String policyVersion) {
        return required(sessionId, "sessionId") + "\u001f" + required(policyVersion, "policyVersion");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
