package com.codepilot.memory.v2.outbox;

/** Durable request to remove one delivered procedure candidate's Session source. */
public record SourceRetractionEntry(
        String idempotencyKey,
        String outboxEntryId,
        SourceRetractionStatus status,
        String governanceReceipt,
        long updatedAtMillis) {
    public SourceRetractionEntry {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey is required");
        }
        if (outboxEntryId == null || outboxEntryId.isBlank()) {
            throw new IllegalArgumentException("outboxEntryId is required");
        }
        status = status == null ? SourceRetractionStatus.PENDING : status;
        governanceReceipt = governanceReceipt == null ? "" : governanceReceipt;
        if (status == SourceRetractionStatus.PROPAGATED && governanceReceipt.isBlank()) {
            throw new IllegalArgumentException("propagated source retraction requires a receipt");
        }
        if (status == SourceRetractionStatus.PENDING && !governanceReceipt.isBlank()) {
            throw new IllegalArgumentException("pending source retraction cannot have a receipt");
        }
    }
}
