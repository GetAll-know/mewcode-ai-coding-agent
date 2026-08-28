package com.codepilot.memory.v2.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PersistentSkillOutboxTest {
    @TempDir Path tempDir;

    @Test
    void enqueueAndAcknowledgementAreIdempotentAcrossRestart() throws Exception {
        Path file = tempDir.resolve("skill-outbox.jsonl");
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(file);
        SkillOutboxEntry first = outbox.enqueue(candidate("candidate-1", "session-1"), 2);
        SkillOutboxEntry duplicate = outbox.enqueue(candidate("candidate-1", "session-1"), 2);
        assertEquals(first.id(), duplicate.id());

        SkillOutboxEntry claimed = outbox.claim(Duration.ofSeconds(2), true).orElseThrow();
        assertEquals(OutboxStatus.IN_FLIGHT, claimed.status());
        SkillOutboxEntry delivered = outbox.acknowledge(claimed.id(), claimed.leaseToken(), "skill-store-receipt");
        assertEquals(OutboxStatus.DELIVERED, delivered.status());
        assertEquals(delivered, outbox.acknowledge(claimed.id(), claimed.leaseToken(), "skill-store-receipt"));

        PersistentSkillOutbox reopened = new PersistentSkillOutbox(file);
        assertEquals(OutboxStatus.DELIVERED,
                reopened.findByIdempotencyKey(first.idempotencyKey()).orElseThrow().status());
        assertTrue(reopened.claim(Duration.ofSeconds(1), true).isEmpty());
    }

    @Test
    void disabledDeliveryDoesNotMutateOrHotLoop() throws Exception {
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("skill-outbox.jsonl"));
        SkillOutboxEntry pending = outbox.enqueue(candidate("candidate-1", "session-1"), 2);
        assertTrue(outbox.claim(Duration.ofSeconds(1), false).isEmpty());
        assertEquals(OutboxStatus.PENDING,
                outbox.findByIdempotencyKey(pending.idempotencyKey()).orElseThrow().status());
        assertEquals(0, outbox.findByIdempotencyKey(pending.idempotencyKey()).orElseThrow().attempts());
    }

    @Test
    void separateOutboxInstancesSerializeEnqueueAndClaim() throws Exception {
        Path file = tempDir.resolve("shared-outbox.jsonl");
        PersistentSkillOutbox firstOutbox = new PersistentSkillOutbox(file);
        PersistentSkillOutbox secondOutbox = new PersistentSkillOutbox(file);
        SkillOutboxEntry first = firstOutbox.enqueue(candidate("candidate-1", "session-1"), 2);
        SkillOutboxEntry duplicate = secondOutbox.enqueue(candidate("candidate-1", "session-1"), 2);
        assertEquals(first.id(), duplicate.id());

        SkillOutboxEntry claimed = firstOutbox.claim(Duration.ofSeconds(5), true).orElseThrow();
        assertTrue(secondOutbox.claim(Duration.ofSeconds(5), true).isEmpty());
        assertTrue(!claimed.leaseToken().isBlank());
    }

    @Test
    void guardedEnqueueCannotCreateCandidateAfterSessionTombstone() throws Exception {
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("guarded-outbox.jsonl"));
        assertThrows(com.codepilot.memory.v2.job.SessionDeletedException.class,
                () -> outbox.enqueueGuarded(candidate("candidate-1", "session-1"), 2, () -> false));
        assertTrue(outbox.statuses().isEmpty());
    }

    @Test
    void procedurePayloadRejectsSensitiveOrRedactedTextBeforePersistence() {
        assertThrows(IllegalArgumentException.class, () -> new ProcedureCandidate(
                "candidate", "session", "scope", "extractor", "hash", List.of(1L),
                "Use token=top-secret-value", "maintenance", "stop safely"));
        assertThrows(IllegalArgumentException.class, () -> new ProcedureCandidate(
                "candidate", "session", "scope", "extractor", "hash", List.of(1L),
                "Use [REDACTED]", "maintenance", "stop safely"));
    }

    @Test
    void expiredLeaseIsRedeliveredAndFiniteRetriesDeadLetter() throws Exception {
        MutableClock clock = new MutableClock(1_000);
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("skill-outbox.jsonl"), clock);
        SkillOutboxEntry pending = outbox.enqueue(candidate("candidate-1", "session-1"), 1);
        SkillOutboxEntry stale = outbox.claim(Duration.ofMillis(10), true).orElseThrow();
        clock.advance(11);
        SkillOutboxEntry redelivered = outbox.claim(Duration.ofMillis(10), true).orElseThrow();
        assertEquals(pending.id(), redelivered.id());
        assertEquals(2, redelivered.attempts());
        assertThrows(IllegalStateException.class,
                () -> outbox.acknowledge(stale.id(), stale.leaseToken(), "stale-receipt"));
        assertEquals(OutboxStatus.DEAD_LETTER,
                outbox.failRetryable(redelivered.id(), redelivered.leaseToken(),
                        "skill-unavailable", Duration.ZERO).status());
    }

    @Test
    void sessionDeletionRetractsPendingAndReportsDeliveredForGovernancePropagation() throws Exception {
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("skill-outbox.jsonl"));
        SkillOutboxEntry pending = outbox.enqueue(candidate("pending", "session-1"), 1);
        SkillOutboxEntry delivered = outbox.enqueue(candidate("delivered", "session-1"), 1);
        SkillOutboxEntry claimed = outbox.claim(Duration.ofSeconds(1), true).orElseThrow();
        assertEquals(pending.id(), claimed.id());
        outbox.acknowledge(claimed.id(), claimed.leaseToken(), "receipt");

        SessionRetraction result = outbox.retractSession("session-1");
        assertEquals(1, result.retractedBeforeDelivery().size());
        assertEquals(delivered.id(), result.retractedBeforeDelivery().getFirst().id());
        assertEquals(1, result.deliveredCandidates().size());
        assertEquals(pending.id(), result.deliveredCandidates().getFirst().id());
        assertEquals(1, outbox.pendingSourceRetractions().size());

        PersistentSkillOutbox reopened = new PersistentSkillOutbox(
                tempDir.resolve("skill-outbox.jsonl"));
        assertEquals(pending.id(), reopened.pendingSourceRetractions().getFirst()
                .deliveredEntry().id());
    }

    @Test
    void replayQuarantinesAStateThatAttemptsToRedeliverAcknowledgedEntry() throws Exception {
        Path file = tempDir.resolve("replay-outbox.jsonl");
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(file);
        SkillOutboxEntry initial = outbox.enqueue(candidate("candidate", "session"), 1);
        SkillOutboxEntry claimed = outbox.claim(Duration.ofSeconds(5), true).orElseThrow();
        SkillOutboxEntry delivered = outbox.acknowledge(
                claimed.id(), claimed.leaseToken(), "skill-receipt");
        SkillOutboxEntry forged = new SkillOutboxEntry(delivered.id(), delivered.idempotencyKey(),
                delivered.candidate(), OutboxStatus.PENDING, 0, delivered.maxRetries(), "", 0,
                "", "", delivered.updatedAtMillis() + 1);
        String line = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(forged)
                + System.lineSeparator();
        java.nio.file.Files.writeString(file, line, java.nio.file.StandardOpenOption.APPEND);

        PersistentSkillOutbox reopened = new PersistentSkillOutbox(file);
        assertEquals(OutboxStatus.DELIVERED,
                reopened.findByIdempotencyKey(initial.idempotencyKey()).orElseThrow().status());
        assertTrue(java.nio.file.Files.exists(file.resolveSibling("replay-outbox.jsonl.corrupt.jsonl")));
    }

    private static ProcedureCandidate candidate(String id, String session) {
        return new ProcedureCandidate(id, session, "profile:project", "extractor-1", "evidence-hash-1",
                List.of(3L, 5L), "Check state before selecting a tool", "code maintenance",
                "stop when repository state is unavailable");
    }

    private static final class MutableClock extends Clock {
        private long millis;
        private MutableClock(long millis) { this.millis = millis; }
        void advance(long amount) { millis += amount; }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}
