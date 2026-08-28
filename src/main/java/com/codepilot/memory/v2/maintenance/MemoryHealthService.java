package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.ScopedMemoryStore;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.job.ExtractionJobStatus;
import com.codepilot.memory.v2.job.MemoryExtractionJobStore;
import com.codepilot.memory.v2.outbox.OutboxStatus;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;
import com.codepilot.memory.v2.retrieval.PersistentLexicalIndex;

import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/** Aggregates operational health without exposing content, paths, queries or exception messages. */
public final class MemoryHealthService {
    private final ScopedMemoryStore stores;
    private final MemoryExtractionJobStore jobs;
    private final PersistentSkillOutbox outbox;
    private final MemoryOperationalMetrics metrics;
    private final Supplier<WorkerProbe> worker;
    private final boolean writeModeEnabled;
    private final PersistentLexicalIndex lexicalIndex;

    public MemoryHealthService(ScopedMemoryStore stores, MemoryExtractionJobStore jobs,
                               PersistentSkillOutbox outbox, MemoryOperationalMetrics metrics,
                               WorkerProbe worker, boolean writeModeEnabled) {
        this.stores = Objects.requireNonNull(stores, "stores");
        this.jobs = jobs;
        this.outbox = outbox;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.worker = worker == null ? WorkerProbe::disabled : () -> worker;
        this.writeModeEnabled = writeModeEnabled;
        this.lexicalIndex = null;
    }

    public MemoryHealthService(ScopedMemoryStore stores, MemoryExtractionJobStore jobs,
                               PersistentSkillOutbox outbox, MemoryOperationalMetrics metrics,
                               Supplier<WorkerProbe> worker, boolean writeModeEnabled) {
        this.stores = Objects.requireNonNull(stores, "stores");
        this.jobs = jobs;
        this.outbox = outbox;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.worker = worker == null ? WorkerProbe::disabled : worker;
        this.writeModeEnabled = writeModeEnabled;
        this.lexicalIndex = null;
    }

    public MemoryHealthService(ScopedMemoryStore stores, MemoryExtractionJobStore jobs,
                               PersistentSkillOutbox outbox, MemoryOperationalMetrics metrics,
                               Supplier<WorkerProbe> worker, boolean writeModeEnabled,
                               PersistentLexicalIndex lexicalIndex) {
        this.stores = Objects.requireNonNull(stores, "stores");
        this.jobs = jobs;
        this.outbox = outbox;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.worker = worker == null ? WorkerProbe::disabled : worker;
        this.writeModeEnabled = writeModeEnabled;
        this.lexicalIndex = lexicalIndex;
    }

    public HealthSnapshot snapshot() {
        LinkedHashSet<HealthCode> codes = new LinkedHashSet<>();
        long eventCount = 0; long indexLag = 0; boolean readable = true; boolean recoveredTail = false;
        EnumMap<MemoryStatus, Long> statuses = new EnumMap<>(MemoryStatus.class);
        EnumMap<MemoryType, Long> types = new EnumMap<>(MemoryType.class);
        try {
            for (var store : stores.scopeStores()) {
                recoveredTail |= store.recoveredTornTail();
                eventCount += store.lastSequence();
            }
            java.util.List<com.codepilot.memory.v2.api.MemoryRecord> records = stores.allCurrent();
            records.forEach(record -> {
                statuses.merge(record.status(), 1L, Long::sum);
                types.merge(record.type(), 1L, Long::sum);
            });
            if (lexicalIndex != null) {
                try {
                    var snapshot = lexicalIndex.snapshot();
                    if (snapshot.rebuildRequired()) {
                        indexLag = records.size();
                        codes.add(HealthCode.INDEX_UNAVAILABLE);
                    } else if (!lexicalIndex.matchesProjection(records)) {
                        indexLag = Math.max(1, Math.abs((long) records.size() - snapshot.documents().size()));
                        codes.add(HealthCode.INDEX_STALE);
                    }
                } catch (Exception ignored) {
                    indexLag = -1;
                    codes.add(HealthCode.INDEX_UNAVAILABLE);
                }
            }
        } catch (Exception ignored) {
            readable = false; codes.add(HealthCode.EVENT_STORE_UNAVAILABLE);
        }
        if (recoveredTail) codes.add(HealthCode.TORN_TAIL_RECOVERED);

        EnumMap<ExtractionJobStatus, Long> jobCounts = new EnumMap<>(ExtractionJobStatus.class);
        if (jobs != null) jobs.statuses().forEach(job -> jobCounts.merge(job.status(), 1L, Long::sum));
        if (jobCounts.getOrDefault(ExtractionJobStatus.DEAD_LETTER, 0L) > 0) codes.add(HealthCode.JOB_DEAD_LETTER);

        EnumMap<OutboxStatus, Long> outboxCounts = new EnumMap<>(OutboxStatus.class);
        if (outbox != null) outbox.statuses().forEach(entry -> outboxCounts.merge(entry.status(), 1L, Long::sum));
        if (outboxCounts.getOrDefault(OutboxStatus.DEAD_LETTER, 0L) > 0) codes.add(HealthCode.OUTBOX_DEAD_LETTER);

        WorkerProbe workerSnapshot = worker.get();
        if (workerSnapshot == null) workerSnapshot = WorkerProbe.disabled();
        if (workerSnapshot.enabled() && !workerSnapshot.alive()) codes.add(HealthCode.WORKER_NOT_ALIVE);
        MemoryOperationalMetrics.Snapshot recall = metrics.snapshot();
        if (recall.degradationRate() > 0.20) codes.add(HealthCode.RECALL_DEGRADATION_HIGH);
        HealthStatus status = !readable ? HealthStatus.DOWN : codes.isEmpty() ? HealthStatus.HEALTHY : HealthStatus.DEGRADED;
        StoreAccess access = !readable ? StoreAccess.UNAVAILABLE
                : writeModeEnabled ? StoreAccess.READ_WRITE : StoreAccess.READ_ONLY;
        return new HealthSnapshot(Instant.now(), status, access, eventCount,
                readable ? 0 : -1, readable ? indexLag : -1, Map.copyOf(statuses), Map.copyOf(types),
                Map.copyOf(jobCounts), Map.copyOf(outboxCounts), workerSnapshot, recall, Set.copyOf(codes));
    }

    public enum HealthStatus { HEALTHY, DEGRADED, DOWN }
    public enum StoreAccess { READ_WRITE, READ_ONLY, UNAVAILABLE }
    public enum HealthCode {
        EVENT_STORE_UNAVAILABLE, TORN_TAIL_RECOVERED, JOB_DEAD_LETTER,
        OUTBOX_DEAD_LETTER, WORKER_NOT_ALIVE, RECALL_DEGRADATION_HIGH,
        INDEX_STALE, INDEX_UNAVAILABLE
    }

    public record WorkerProbe(boolean enabled, boolean alive, Instant lastSuccessAt) {
        public static WorkerProbe disabled() { return new WorkerProbe(false, false, null); }
    }

    public record HealthSnapshot(Instant observedAt, HealthStatus status, StoreAccess storeAccess,
                                 long eventCount, long projectionLagEvents, long indexLagEvents,
                                 Map<MemoryStatus, Long> memoryStatuses,
                                 Map<MemoryType, Long> memoryTypes,
                                 Map<ExtractionJobStatus, Long> jobStatuses,
                                 Map<OutboxStatus, Long> outboxStatuses,
                                 WorkerProbe worker, MemoryOperationalMetrics.Snapshot recall,
                                 Set<HealthCode> codes) {
        public HealthSnapshot {
            memoryStatuses = Map.copyOf(memoryStatuses); memoryTypes = Map.copyOf(memoryTypes);
            jobStatuses = Map.copyOf(jobStatuses); outboxStatuses = Map.copyOf(outboxStatuses);
            codes = Set.copyOf(codes);
        }
    }
}
