package com.codepilot.memory.v2.outbox;

import java.util.Objects;

public record SkillOutboxEntry(
        String id,
        String idempotencyKey,
        ProcedureCandidate candidate,
        OutboxStatus status,
        int attempts,
        int maxRetries,
        String leaseToken,
        long leaseUntilMillis,
        String consumerReceipt,
        String errorCode,
        long updatedAtMillis) {
    public SkillOutboxEntry {
        id = required(id, "id");
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        candidate = Objects.requireNonNull(candidate, "candidate");
        status = status == null ? OutboxStatus.PENDING : status;
        if (attempts < 0 || maxRetries < 0) throw new IllegalArgumentException("retry counts must be non-negative");
        leaseToken = leaseToken == null ? "" : leaseToken;
        if (status == OutboxStatus.IN_FLIGHT && leaseToken.isBlank()) {
            throw new IllegalArgumentException("in-flight entries require a lease token");
        }
        if (status != OutboxStatus.IN_FLIGHT && !leaseToken.isBlank()) {
            throw new IllegalArgumentException("only in-flight entries may retain a lease token");
        }
        consumerReceipt = consumerReceipt == null ? "" : consumerReceipt;
        errorCode = errorCode == null ? "" : errorCode;
    }

    public boolean leaseExpired(long nowMillis) {
        return status == OutboxStatus.IN_FLIGHT && leaseUntilMillis > 0 && leaseUntilMillis <= nowMillis;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
