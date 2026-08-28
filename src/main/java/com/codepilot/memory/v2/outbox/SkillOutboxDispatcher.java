package com.codepilot.memory.v2.outbox;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Performs one durable at-least-once handoff without owning a scheduling thread. */
public final class SkillOutboxDispatcher {
    private final PersistentSkillOutbox outbox;
    private final ProcedureCandidateDelivery delivery;
    private final Duration lease;
    private final Duration retryBackoff;

    public SkillOutboxDispatcher(
            PersistentSkillOutbox outbox,
            ProcedureCandidateDelivery delivery,
            Duration lease,
            Duration retryBackoff) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        if (lease == null || lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }
        if (retryBackoff == null || retryBackoff.isNegative()) {
            throw new IllegalArgumentException("retryBackoff must be non-negative");
        }
        this.lease = lease;
        this.retryBackoff = retryBackoff;
    }

    public Optional<SkillOutboxEntry> deliverNext(boolean deliveryEnabled) throws Exception {
        Optional<SkillOutboxEntry> claim = outbox.claim(lease, deliveryEnabled);
        if (claim.isEmpty()) return Optional.empty();
        SkillOutboxEntry entry = claim.get();
        try {
            String receipt = delivery.persist(entry.candidate(), entry.idempotencyKey());
            if (receipt == null || receipt.isBlank()) {
                return Optional.of(outbox.failPermanent(
                        entry.id(), entry.leaseToken(), "consumer-receipt-missing"));
            }
            return Optional.of(outbox.acknowledge(entry.id(), entry.leaseToken(), receipt));
        } catch (SecurityException | IllegalArgumentException permanent) {
            return Optional.of(outbox.failPermanent(
                    entry.id(), entry.leaseToken(), "consumer-rejected"));
        } catch (Exception retryable) {
            return Optional.of(outbox.failRetryable(
                    entry.id(), entry.leaseToken(), "consumer-unavailable", retryBackoff));
        }
    }

    /** Propagates one durable source deletion; failures remain pending for a later retry. */
    public Optional<SourceRetractionEntry> deliverNextSourceRetraction(boolean deliveryEnabled)
            throws Exception {
        if (!deliveryEnabled) return Optional.empty();
        List<PendingSourceRetraction> pending = outbox.pendingSourceRetractions();
        if (pending.isEmpty()) return Optional.empty();
        PendingSourceRetraction item = pending.getFirst();
        SkillOutboxEntry delivered = item.deliveredEntry();
        try {
            String receipt = delivery.retractSource(delivered.candidate(),
                    delivered.consumerReceipt(), "memory-governance", "source-session-deleted");
            if (receipt == null || receipt.isBlank()) return Optional.empty();
            return Optional.of(outbox.acknowledgeSourceRetraction(
                    item.retraction().idempotencyKey(), receipt));
        } catch (Exception retryable) {
            return Optional.empty();
        }
    }
}
