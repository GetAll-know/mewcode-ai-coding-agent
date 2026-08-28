package com.codepilot.evolution.job;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DistillationJobStoreTest {
    @TempDir Path temp;

    @Test
    void creationIsIdempotentAndLeaseCanBeRecovered() throws Exception {
        Path file = temp.resolve("jobs.jsonl");
        var store = new DistillationJobStore(file);
        var first = store.create("session-1", "session-1:pipeline:policy", 1);
        assertSame(first, store.create("session-1", "session-1:pipeline:policy", 1));
        var claimed = store.claim(Duration.ofMillis(1)).orElseThrow();
        Thread.sleep(5);
        var reclaimed = store.claim(Duration.ofSeconds(1)).orElseThrow();
        assertEquals(DistillationJobStatus.RUNNING, reclaimed.status());
        assertEquals(2, reclaimed.attempts());
        assertEquals(1, store.statuses().size());
        assertTrue(Files.size(file) > 0);
    }

    @Test
    void retryAndSkipAreExplicitStateTransitions() throws Exception {
        var store = new DistillationJobStore(temp.resolve("jobs.jsonl"));
        var skipped = store.create("session-2", "key-2", 2);
        store.skip(skipped.id(), "opted-out");
        assertEquals(DistillationJobStatus.SKIPPED, store.statuses().getFirst().status());
        store.retryNow(skipped.id());
        assertEquals(DistillationJobStatus.RETRY_WAIT, store.statuses().getFirst().status());
    }

    @Test void backoffDefersClaimAndCorruptRecordsAreQuarantined() throws Exception {
        Path file=temp.resolve("recover.jsonl");
        var store=new DistillationJobStore(file);
        var job=store.create("session-3","key-3",2);
        store.claim(Duration.ofSeconds(1)).orElseThrow();
        store.fail(job.id(),"temporary",Duration.ofSeconds(30));
        assertTrue(store.claim(Duration.ofSeconds(1)).isEmpty());
        Files.writeString(file,"not-json"+System.lineSeparator(),java.nio.file.StandardOpenOption.APPEND);
        var recovered=new DistillationJobStore(file);
        assertEquals(1,recovered.statuses().size());
        assertTrue(Files.isRegularFile(file.resolveSibling("recover.jsonl.corrupt.jsonl")));
    }

    @Test void permanentFailureMovesRunningJobDirectlyToDeadLetter() throws Exception {
        var store = new DistillationJobStore(temp.resolve("permanent.jsonl"));
        var job = store.create("session-4", "key-4", 5);
        store.claim(Duration.ofSeconds(1)).orElseThrow();
        store.failPermanent(job.id(), "permanent: policy rejected");
        assertEquals(DistillationJobStatus.DEAD_LETTER, store.statuses().getFirst().status());
        assertEquals(1, store.statuses().getFirst().attempts());
    }

    @Test void wallClockRollbackDoesNotExpireLeaseAndForwardJumpDoes() throws Exception {
        var clock = new MutableClock(Instant.parse("2026-08-17T00:00:00Z"));
        var store = new DistillationJobStore(temp.resolve("clock.jsonl"), clock);
        store.create("session-clock", "key-clock", 2);
        store.claim(Duration.ofMinutes(2)).orElseThrow();

        clock.set(Instant.parse("2026-08-16T23:00:00Z"));
        assertTrue(store.claim(Duration.ofMinutes(2)).isEmpty());

        clock.set(Instant.parse("2026-08-17T00:03:00Z"));
        assertEquals(2, store.claim(Duration.ofMinutes(2)).orElseThrow().attempts());
    }

    @Test void diskFullAndPermissionFailuresDoNotAdvanceStateAndCanBeRetried() throws Exception {
        for (String reason : java.util.List.of("disk full", "access denied")) {
            var injected = new AtomicReference<String>(reason);
            Path file = temp.resolve(reason.replace(' ', '-') + ".jsonl");
            var store = new DistillationJobStore(file, Clock.systemUTC(), (path, content) -> {
                String failure = injected.getAndSet(null);
                if (failure != null) throw new IOException(failure);
                Files.writeString(path, content, java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            });

            IOException failure = assertThrows(IOException.class,
                    () -> store.create("session-io", "key-" + reason, 1));
            assertEquals(reason, failure.getMessage());
            assertTrue(store.statuses().isEmpty());
            assertEquals(DistillationJobStatus.PENDING,
                    store.create("session-io", "key-" + reason, 1).status());
        }
    }

    private static final class MutableClock extends Clock {
        private volatile Instant instant;
        private MutableClock(Instant instant) { this.instant = instant; }
        void set(Instant value) { instant = value; }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
