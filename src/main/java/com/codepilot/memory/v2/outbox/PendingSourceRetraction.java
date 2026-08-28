package com.codepilot.memory.v2.outbox;

import java.util.Objects;

public record PendingSourceRetraction(
        SourceRetractionEntry retraction,
        SkillOutboxEntry deliveredEntry) {
    public PendingSourceRetraction {
        Objects.requireNonNull(retraction, "retraction");
        Objects.requireNonNull(deliveredEntry, "deliveredEntry");
        if (deliveredEntry.status() != OutboxStatus.DELIVERED) {
            throw new IllegalArgumentException("source retraction requires a delivered Outbox entry");
        }
        if (!retraction.outboxEntryId().equals(deliveredEntry.id())) {
            throw new IllegalArgumentException("source retraction Outbox entry mismatch");
        }
    }
}
