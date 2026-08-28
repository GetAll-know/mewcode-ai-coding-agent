package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.ScopedMemoryStore;
import com.codepilot.memory.v2.job.ExtractionJobMetadata;
import com.codepilot.memory.v2.job.ExtractionJobStatus;
import com.codepilot.memory.v2.job.MemoryExtractionJobStore;
import com.codepilot.memory.v2.outbox.OutboxStatus;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;
import com.codepilot.memory.v2.outbox.ProcedureCandidate;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MaintenanceObservabilityTest {
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    @TempDir Path temporary;

    @Test void maintenanceStateIsDurableMonotonicAndIdempotent() throws Exception {
        Path root = temporary.resolve("state");
        String runId = "archive-" + "a".repeat(64);
        MaintenanceStateStore store = new MaintenanceStateStore(root);
        store.begin(runId, 3, NOW);
        store.begin(runId, 3, NOW.plusSeconds(1));
        assertEquals(1, Files.readAllLines(root.resolve("maintenance-state.jsonl")).size());
        store.checkpoint(runId, 3, 1, NOW.plusSeconds(2));
        store.fail(runId, 3, 1, MaintenanceStateStore.FailureCode.STORE_UNAVAILABLE, NOW.plusSeconds(3));

        MaintenanceStateStore reopened = new MaintenanceStateStore(root);
        assertEquals(MaintenanceStateStore.Status.FAILED, reopened.state(runId).status());
        assertEquals(1, reopened.state(runId).completedActions());
        reopened.begin(runId, 3, NOW.plusSeconds(4));
        reopened.checkpoint(runId, 3, 3, NOW.plusSeconds(5));
        reopened.complete(runId, 3, NOW.plusSeconds(6));

        var complete = new MaintenanceStateStore(root).state(runId);
        assertEquals(MaintenanceStateStore.Status.COMPLETED, complete.status());
        assertEquals(2, complete.attempts());
        assertEquals(3, complete.completedActions());
    }

    @Test void metricsUseABoundedWindowAndExposeOnlyStableCodes() {
        MemoryOperationalMetrics metrics = new MemoryOperationalMetrics(3);
        metrics.recordRecall(5, MemoryOperationalMetrics.DegradationCode.NONE, false, NOW);
        metrics.recordRecall(20, MemoryOperationalMetrics.DegradationCode.DEADLINE, true, NOW);
        metrics.recordRecall(10, MemoryOperationalMetrics.DegradationCode.BUDGET, true, NOW);
        metrics.recordRecall(15, MemoryOperationalMetrics.DegradationCode.NONE, false, NOW);

        var snapshot = metrics.snapshot();
        assertEquals(3, snapshot.recallCount());
        assertEquals(2, snapshot.degradedCount());
        assertEquals(2, snapshot.budgetTruncations());
        assertEquals(20, snapshot.p95DurationMillis());
        assertEquals(Map.of(MemoryOperationalMetrics.DegradationCode.DEADLINE, 1L,
                MemoryOperationalMetrics.DegradationCode.BUDGET, 1L), snapshot.degradationCodes());
    }

    @Test void healthSnapshotCountsQueuesAndNeverCarriesPayloadText() throws Exception {
        String scope = "profile:test:project:one";
        JsonlMemoryStore memory = new JsonlMemoryStore(temporary.resolve("memory"), scope);
        try (ScopedMemoryStore scoped = new ScopedMemoryStore(Map.of(scope, memory))) {
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            MemoryExtractionJobStore jobs = new MemoryExtractionJobStore(temporary.resolve("jobs/jobs.jsonl"), clock);
            jobs.create("session-sensitive", new ExtractionJobMetadata("p", "prompt", "schema", "extractor", "", "redact"), 2);
            PersistentSkillOutbox outbox = new PersistentSkillOutbox(temporary.resolve("outbox/outbox.jsonl"), clock);
            outbox.enqueue(new ProcedureCandidate("candidate-1", "session-sensitive", scope, "extractor", "hash",
                    List.of(1L), "safe procedure", "safe context", "safe boundary"), 2);
            MemoryOperationalMetrics metrics = new MemoryOperationalMetrics(10);
            metrics.recordRecall(30, MemoryOperationalMetrics.DegradationCode.DEADLINE, true, NOW);

            var health = new MemoryHealthService(scoped, jobs, outbox, metrics,
                    new MemoryHealthService.WorkerProbe(true, false, null), true).snapshot();

            assertEquals(MemoryHealthService.HealthStatus.DEGRADED, health.status());
            assertEquals(1, health.jobStatuses().get(ExtractionJobStatus.PENDING));
            assertEquals(1, health.outboxStatuses().get(OutboxStatus.PENDING));
            assertTrue(health.codes().contains(MemoryHealthService.HealthCode.WORKER_NOT_ALIVE));
            assertTrue(health.codes().contains(MemoryHealthService.HealthCode.RECALL_DEGRADATION_HIGH));
            String rendered = health.toString();
            assertFalse(rendered.contains("session-sensitive"));
            assertFalse(rendered.contains("safe procedure"));
            assertFalse(rendered.contains(temporary.toString()));
        }
    }
}
