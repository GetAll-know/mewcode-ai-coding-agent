package com.codepilot.memory.v2.job;

import com.codepilot.memory.v2.extraction.CandidateBatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MemoryExtractionJobStoreTest {
    @TempDir Path tempDir;

    @Test
    void enqueueIsIdempotentAndStateSurvivesRestart() throws Exception {
        Path file = tempDir.resolve("jobs.jsonl");
        MutableClock clock = new MutableClock(1_000);
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(file, clock);
        ExtractionJob first = store.create("session", metadata(), 2);
        ExtractionJob duplicate = store.create("session", metadata(), 2);
        assertEquals(first.id(), duplicate.id());

        ExtractionJob claimed = store.claim(Duration.ofSeconds(5), SessionTombstoneChecker.none()).orElseThrow();
        store.recordValidation(claimed.id(), claimed.leaseToken(), "valid");
        store.complete(claimed.id(), claimed.leaseToken(), 41);

        MemoryExtractionJobStore reopened = new MemoryExtractionJobStore(file, clock);
        ExtractionJob persisted = reopened.findByIdempotencyKey(first.idempotencyKey()).orElseThrow();
        assertEquals(ExtractionJobStatus.SUCCEEDED, persisted.status());
        assertEquals("valid", persisted.validationResult());
        assertEquals(41, persisted.commitSequence());
    }

    @Test
    void separateStoreInstancesSerializeCreationAndClaim() throws Exception {
        Path file = tempDir.resolve("shared-jobs.jsonl");
        MemoryExtractionJobStore firstStore = new MemoryExtractionJobStore(file);
        MemoryExtractionJobStore secondStore = new MemoryExtractionJobStore(file);
        ExtractionJob first = firstStore.create("session", metadata(), 2);
        ExtractionJob duplicate = secondStore.create("session", metadata(), 2);
        assertEquals(first.id(), duplicate.id());

        ExtractionJob claimed = firstStore.claim(Duration.ofSeconds(5), SessionTombstoneChecker.none()).orElseThrow();
        assertTrue(secondStore.claim(Duration.ofSeconds(5), SessionTombstoneChecker.none()).isEmpty());
        assertFalse(claimed.leaseToken().isBlank());
    }

    @Test
    void recoversExpiredLeaseAndEventuallyDeadLetters() throws Exception {
        MutableClock clock = new MutableClock(1_000);
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(tempDir.resolve("jobs.jsonl"), clock);
        ExtractionJob job = store.create("session", metadata(), 1);
        ExtractionJob stale = store.claim(Duration.ofMillis(10), SessionTombstoneChecker.none()).orElseThrow();
        clock.advance(11);
        ExtractionJob reclaimed = store.claim(Duration.ofMillis(10), SessionTombstoneChecker.none()).orElseThrow();
        assertEquals(job.id(), reclaimed.id());
        assertEquals(2, reclaimed.attempts());
        assertThrows(IllegalStateException.class,
                () -> store.complete(stale.id(), stale.leaseToken(), 9));

        ExtractionJob dead = store.failRetryable(job.id(), reclaimed.leaseToken(), "model-timeout", Duration.ZERO);
        assertEquals(ExtractionJobStatus.DEAD_LETTER, dead.status());
    }

    @Test
    void tombstoneSkipsBeforeClaimAndCancellationCoversRunningJobs() throws Exception {
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(tempDir.resolve("jobs.jsonl"));
        ExtractionJob deleted = store.create("deleted", metadata(), 1);
        assertTrue(store.claim(Duration.ofSeconds(1), session -> session.equals("deleted")).isEmpty());
        assertEquals(ExtractionJobStatus.SKIPPED,
                store.findByIdempotencyKey(deleted.idempotencyKey()).orElseThrow().status());

        ExtractionJob running = store.create("running", new ExtractionJobMetadata(
                "policy-2", "prompt-1", CandidateBatch.CURRENT_SCHEMA_VERSION,
                "extractor-1", "model-1", "redaction-1"), 1);
        store.claim(Duration.ofSeconds(1), SessionTombstoneChecker.none()).orElseThrow();
        assertEquals(1, store.cancelSession("running", "session-deleted"));
        assertEquals(ExtractionJobStatus.CANCELLED,
                store.findByIdempotencyKey(running.idempotencyKey()).orElseThrow().status());
    }

    @Test
    void deletionBarrierBeforeEnqueueCreatesCancelledJobAndSurvivesRestart() throws Exception {
        Path file = tempDir.resolve("before-enqueue.jsonl");
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(file);
        assertEquals(0, store.cancelSession("deleted-before-enqueue", "session-deleted"));
        ExtractionJob created = store.create("deleted-before-enqueue", metadata(), 2);
        assertEquals(ExtractionJobStatus.CANCELLED, created.status());
        assertTrue(store.claim(Duration.ofSeconds(1), SessionTombstoneChecker.none()).isEmpty());

        MemoryExtractionJobStore reopened = new MemoryExtractionJobStore(file);
        assertEquals(ExtractionJobStatus.CANCELLED,
                reopened.findByIdempotencyKey(created.idempotencyKey()).orElseThrow().status());
        assertEquals(0, reopened.cancelSession("deleted-before-enqueue", "session-deleted"));
    }

    @Test
    void cancellationAfterClaimMakesStaleWorkerCompletionImpossible() throws Exception {
        Path file = tempDir.resolve("after-claim.jsonl");
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(file);
        ExtractionJob created = store.create("deleted-after-claim", metadata(), 2);
        ExtractionJob claimed = store.claim(Duration.ofSeconds(5), SessionTombstoneChecker.none()).orElseThrow();
        assertEquals(1, store.cancelSession("deleted-after-claim", "session-deleted"));
        assertEquals(ExtractionJobStatus.CANCELLED, store.findByIdempotencyKey(created.idempotencyKey()).orElseThrow().status());
        assertThrows(IllegalStateException.class,
                () -> store.complete(claimed.id(), claimed.leaseToken(), 9));
    }

    @Test
    void commitCoordinatorRunsAppendInsideSecondCheckGate() throws Exception {
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(tempDir.resolve("jobs.jsonl"));
        ExtractionJob job = store.create("session", metadata(), 1);
        store.claim(Duration.ofSeconds(1), SessionTombstoneChecker.none()).orElseThrow();
        AtomicBoolean lockHeld = new AtomicBoolean();
        AtomicBoolean appendedUnderLock = new AtomicBoolean();
        SessionCommitGate gate = (sessionId, append) -> {
            assertEquals("session", sessionId);
            lockHeld.set(true);
            append.append(91);
            lockHeld.set(false);
            return 91;
        };

        ExtractionJob claimed = store.findByIdempotencyKey(job.idempotencyKey()).orElseThrow();
        long sequence = new ExtractionCommitCoordinator(store).commit(claimed, gate,
                commitSequence -> appendedUnderLock.set(lockHeld.get() && commitSequence == 91));
        assertEquals(91, sequence);
        assertTrue(appendedUnderLock.get());
        assertEquals(ExtractionJobStatus.SUCCEEDED,
                store.findByIdempotencyKey(job.idempotencyKey()).orElseThrow().status());
    }

    @Test
    void replayQuarantinesAStateThatAttemptsToResurrectCompletedJob() throws Exception {
        Path file = tempDir.resolve("replay-jobs.jsonl");
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(file);
        ExtractionJob initial = store.create("session", metadata(), 1);
        ExtractionJob claimed = store.claim(Duration.ofSeconds(5), SessionTombstoneChecker.none()).orElseThrow();
        ExtractionJob completed = store.complete(claimed.id(), claimed.leaseToken(), 12);
        ExtractionJob forged = new ExtractionJob(completed.id(), completed.sessionId(), completed.idempotencyKey(),
                completed.metadata(), ExtractionJobStatus.PENDING, 0, completed.maxRetries(), "", 0,
                "not-run", "", 0, completed.updatedAtMillis() + 1);
        String line = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(forged)
                + System.lineSeparator();
        java.nio.file.Files.writeString(file, line, java.nio.file.StandardOpenOption.APPEND);

        MemoryExtractionJobStore reopened = new MemoryExtractionJobStore(file);
        assertEquals(ExtractionJobStatus.SUCCEEDED,
                reopened.findByIdempotencyKey(initial.idempotencyKey()).orElseThrow().status());
        assertTrue(java.nio.file.Files.exists(file.resolveSibling("replay-jobs.jsonl.corrupt.jsonl")));
    }

    private static ExtractionJobMetadata metadata() {
        return new ExtractionJobMetadata("policy-1", "prompt-1", CandidateBatch.CURRENT_SCHEMA_VERSION,
                "extractor-1", "model-1", "redaction-1");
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
