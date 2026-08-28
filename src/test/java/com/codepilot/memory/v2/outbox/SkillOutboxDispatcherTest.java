package com.codepilot.memory.v2.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillOutboxDispatcherTest {
    @TempDir Path tempDir;

    @Test
    void persistsConsumerStateBeforeAcknowledgingAndRecoversLostResponse() throws Exception {
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("outbox.jsonl"));
        outbox.enqueue(candidate(), 2);
        Map<String, String> skillStore = new HashMap<>();
        AtomicInteger calls = new AtomicInteger();
        ProcedureCandidateDelivery consumer = (candidate, key) -> {
            String receipt = skillStore.computeIfAbsent(key, ignored -> "skill-candidate-41");
            if (calls.getAndIncrement() == 0) throw new java.net.SocketTimeoutException("response lost");
            return receipt;
        };
        SkillOutboxDispatcher dispatcher = new SkillOutboxDispatcher(
                outbox, consumer, Duration.ofSeconds(5), Duration.ZERO);

        assertEquals(OutboxStatus.RETRY_WAIT, dispatcher.deliverNext(true).orElseThrow().status());
        assertEquals(OutboxStatus.DELIVERED, dispatcher.deliverNext(true).orElseThrow().status());
        assertEquals(1, skillStore.size());
        assertEquals(2, calls.get());
    }

    @Test
    void disabledDeliveryDoesNotClaimOrInvokeConsumer() throws Exception {
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(tempDir.resolve("outbox.jsonl"));
        SkillOutboxEntry pending = outbox.enqueue(candidate(), 2);
        AtomicInteger calls = new AtomicInteger();
        SkillOutboxDispatcher dispatcher = new SkillOutboxDispatcher(outbox,
                (candidate, key) -> { calls.incrementAndGet(); return "receipt"; },
                Duration.ofSeconds(5), Duration.ZERO);

        assertTrue(dispatcher.deliverNext(false).isEmpty());
        assertEquals(0, calls.get());
        assertEquals(OutboxStatus.PENDING,
                outbox.findByIdempotencyKey(pending.idempotencyKey()).orElseThrow().status());
    }

    @Test
    void deliveredSourceDeletionSurvivesRestartAndWaitsWhenConsumerIsDisabled() throws Exception {
        Path path = tempDir.resolve("source-retraction-outbox.jsonl");
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(path);
        SkillOutboxEntry pending = outbox.enqueue(candidate(), 2);
        SkillOutboxEntry claimed = outbox.claim(Duration.ofSeconds(5), true).orElseThrow();
        outbox.acknowledge(claimed.id(), claimed.leaseToken(), "stable-delivery-receipt");
        outbox.retractSession("session-1");

        PersistentSkillOutbox reopened = new PersistentSkillOutbox(path);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> observedReceipt = new AtomicReference<>();
        ProcedureCandidateDelivery consumer = new ProcedureCandidateDelivery() {
            @Override public String persist(ProcedureCandidate candidate, String key) {
                throw new AssertionError("candidate must not be delivered again");
            }
            @Override public String retractSource(ProcedureCandidate candidate,
                                                  String consumerReceipt,
                                                  String actor, String reason) {
                calls.incrementAndGet();
                observedReceipt.set(consumerReceipt);
                return "stable-governance-receipt";
            }
        };
        SkillOutboxDispatcher dispatcher = new SkillOutboxDispatcher(
                reopened, consumer, Duration.ofSeconds(5), Duration.ZERO);

        assertTrue(dispatcher.deliverNextSourceRetraction(false).isEmpty());
        assertEquals(0, calls.get());
        assertEquals(SourceRetractionStatus.PENDING,
                reopened.sourceRetractionStatuses().getFirst().status());
        assertEquals(SourceRetractionStatus.PROPAGATED,
                dispatcher.deliverNextSourceRetraction(true).orElseThrow().status());
        assertEquals(1, calls.get());
        assertEquals("stable-delivery-receipt", observedReceipt.get());
        assertEquals(pending.id(), reopened.sourceRetractionStatuses().getFirst().outboxEntryId());

        PersistentSkillOutbox afterRestart = new PersistentSkillOutbox(path);
        assertTrue(afterRestart.pendingSourceRetractions().isEmpty());
        assertEquals(SourceRetractionStatus.PROPAGATED,
                afterRestart.sourceRetractionStatuses().getFirst().status());
    }

    private static ProcedureCandidate candidate() {
        return new ProcedureCandidate("candidate-1", "session-1", "profile:project",
                "extractor-1", "evidence-hash", List.of(1L),
                "Inspect state before selecting the next tool", "maintenance tasks",
                "Stop when repository state cannot be verified");
    }
}
