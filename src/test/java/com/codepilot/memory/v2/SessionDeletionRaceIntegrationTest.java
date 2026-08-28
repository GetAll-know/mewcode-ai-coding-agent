package com.codepilot.memory.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.RetrievalBudget;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import com.codepilot.memory.v2.extraction.AdmissionContext;
import com.codepilot.memory.v2.extraction.CandidateBatch;
import com.codepilot.memory.v2.extraction.CandidateJsonParser;
import com.codepilot.memory.v2.extraction.CandidateValidator;
import com.codepilot.memory.v2.extraction.EvidenceAuthority;
import com.codepilot.memory.v2.extraction.MemoryAdmissionPolicy;
import com.codepilot.memory.v2.extraction.SanitizedTrajectory;
import com.codepilot.memory.v2.governance.SessionTombstoneStore;
import com.codepilot.memory.v2.job.ExtractionCommitCoordinator;
import com.codepilot.memory.v2.job.ExtractionJob;
import com.codepilot.memory.v2.job.ExtractionJobMetadata;
import com.codepilot.memory.v2.job.ExtractionJobStatus;
import com.codepilot.memory.v2.job.MemoryExtractionJobStore;
import com.codepilot.memory.v2.job.MemoryExtractionWorker;
import com.codepilot.memory.v2.job.SessionCommitGate;
import com.codepilot.memory.v2.job.SessionDeletedException;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionDeletionRaceIntegrationTest {
    private static final String SCOPE_KEY = "profile:p:user";
    private static final String SESSION_ID = "session-race";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir Path temporary;

    @Test
    void deletionBeforeEnqueueCannotCreateRunnableJob() throws Exception {
        Fixture fixture = fixture("before-enqueue", MemoryCandidateSink.CandidateWriteObserver.none());
        fixture.governance.deleteSession(SESSION_ID, "user", "privacy request", true);

        ExtractionJob created = fixture.createJob();

        assertEquals(ExtractionJobStatus.CANCELLED, created.status());
        assertTrue(fixture.jobs.claim(Duration.ofSeconds(5), fixture.tombstones::contains).isEmpty());
        assertDeletedSourceIsInvisible(fixture);

        MemoryExtractionJobStore restarted = new MemoryExtractionJobStore(fixture.jobsPath);
        ExtractionJob restored = restarted.findByIdempotencyKey(created.idempotencyKey()).orElseThrow();
        assertEquals(ExtractionJobStatus.CANCELLED, restored.status());
        assertTrue(restarted.claim(Duration.ofSeconds(5), fixture.tombstones::contains).isEmpty());
    }

    @Test
    void deletionAfterClaimCancelsLeaseAndBlocksCommit() throws Exception {
        Fixture fixture = fixture("after-claim", MemoryCandidateSink.CandidateWriteObserver.none());
        fixture.createJob();
        ExtractionJob claimed = fixture.jobs.claim(Duration.ofSeconds(5), fixture.tombstones::contains)
                .orElseThrow();
        AtomicBoolean appendCalled = new AtomicBoolean();

        fixture.governance.deleteSession(SESSION_ID, "user", "privacy request", true);

        assertThrows(IllegalStateException.class, () -> new ExtractionCommitCoordinator(fixture.jobs)
                .commit(claimed, (sessionId, append) -> {
                    appendCalled.set(true);
                    append.append(1);
                    return 1;
                }, ignored -> appendCalled.set(true)));
        assertFalse(appendCalled.get());
        assertEquals(ExtractionJobStatus.CANCELLED, fixture.currentJob().status());
        assertTrue(fixture.jobs.claim(Duration.ofSeconds(5), fixture.tombstones::contains).isEmpty());
        assertDeletedSourceIsInvisible(fixture);
    }

    @Test
    void deletionAfterModelExtractionBeforeWriteCancelsWithoutMemory() throws Exception {
        Fixture fixture = fixture("after-extraction", MemoryCandidateSink.CandidateWriteObserver.none());
        fixture.createJob();
        AtomicInteger extractions = new AtomicInteger();
        MemoryExtractionWorker worker = fixture.worker(
                trajectory -> {
                    extractions.incrementAndGet();
                    return validJson();
                },
                candidate -> {
                    fixture.governance.deleteSession(SESSION_ID, "user", "privacy request", true);
                    return activeAdmission();
                });

        ExtractionJob result = worker.processNext().orElseThrow();

        assertEquals(1, extractions.get());
        assertEquals(ExtractionJobStatus.CANCELLED, result.status());
        assertEquals("session-deleted", result.errorCode());
        assertTrue(worker.processNext().isEmpty(), "a retry must not reclaim the deleted Session");
        assertDeletedSourceIsInvisible(fixture);
    }

    @Test
    void deletionAfterCandidateEventRemovesEvidenceAndBlocksActivation() throws Exception {
        Fixture[] holder = new Fixture[1];
        AtomicInteger createdEvents = new AtomicInteger();
        Fixture fixture = fixture("after-candidate", (eventType, scopeKey) -> {
            if (MemoryEventTypes.CANDIDATE_CREATED.equals(eventType)) {
                createdEvents.incrementAndGet();
                holder[0].governance.deleteSession(SESSION_ID, "user", "privacy request", true);
            }
        });
        holder[0] = fixture;
        fixture.createJob();
        MemoryExtractionWorker worker = fixture.worker(ignored -> validJson(), ignored -> activeAdmission());

        ExtractionJob result = worker.processNext().orElseThrow();

        assertEquals(1, createdEvents.get());
        assertEquals(ExtractionJobStatus.CANCELLED, result.status());
        MemoryRecord record = fixture.onlyRecord();
        assertEquals(MemoryStatus.RETRACTED, record.status());
        assertTrue(record.evidenceSet().stream().allMatch(evidence -> evidence.status() == EvidenceStatus.REMOVED));
        List<String> eventTypes = fixture.memory.history(record.id()).stream().map(event -> event.eventType()).toList();
        assertTrue(eventTypes.contains(MemoryEventTypes.CANDIDATE_CREATED));
        assertTrue(eventTypes.contains(MemoryEventTypes.EVIDENCE_REMOVED));
        assertFalse(eventTypes.contains(MemoryEventTypes.ACTIVATED));
        assertTrue(worker.processNext().isEmpty());
        assertDeletedSourceIsInvisible(fixture);
    }

    @Test
    void deletionAfterActivationBeforeIndexUpdateHidesMemoryPermanently() throws Exception {
        Fixture[] holder = new Fixture[1];
        AtomicInteger activatedEvents = new AtomicInteger();
        Fixture fixture = fixture("before-index", (eventType, scopeKey) -> {
            if (MemoryEventTypes.ACTIVATED.equals(eventType)) {
                activatedEvents.incrementAndGet();
                holder[0].governance.deleteSession(SESSION_ID, "user", "privacy request", true);
            }
        });
        holder[0] = fixture;
        fixture.createJob();
        MemoryExtractionWorker worker = fixture.worker(ignored -> validJson(), ignored -> activeAdmission());

        ExtractionJob result = worker.processNext().orElseThrow();

        assertEquals(1, activatedEvents.get());
        assertEquals(ExtractionJobStatus.CANCELLED, result.status());
        MemoryRecord record = fixture.onlyRecord();
        List<String> eventTypes = fixture.memory.history(record.id()).stream().map(event -> event.eventType()).toList();
        assertTrue(eventTypes.contains(MemoryEventTypes.ACTIVATED), "activation must precede deletion in this race");
        assertTrue(eventTypes.contains(MemoryEventTypes.EVIDENCE_REMOVED));
        assertDeletedSourceIsInvisible(fixture);

        long sequenceAfterFirstDeletion = fixture.memory.lastSequence();
        fixture.governance.deleteSession(SESSION_ID, "user", "privacy request", true);
        assertEquals(sequenceAfterFirstDeletion, fixture.memory.lastSequence(), "repeated deletion must be idempotent");
        fixture.memory.rebuildProjection();
        assertDeletedSourceIsInvisible(fixture);
        assertTrue(worker.processNext().isEmpty());

        fixture.memory.close();
        try (JsonlMemoryStore restarted = new JsonlMemoryStore(
                fixture.memoryPath, SCOPE_KEY, Duration.ofSeconds(5), false, fixture.tombstones)) {
            restarted.rebuildProjection();
            assertTrue(restarted.allCurrent().stream().noneMatch(memory -> memory.status() == MemoryStatus.ACTIVE));
            assertTrue(restarted.allCurrent().stream().flatMap(memory -> memory.evidenceSet().stream())
                    .noneMatch(evidence -> evidence.sessionId().equals(SESSION_ID)
                            && evidence.status() == EvidenceStatus.ACTIVE));
        }
    }

    private Fixture fixture(String name, MemoryCandidateSink.CandidateWriteObserver observer) throws Exception {
        Path root = temporary.resolve(name);
        Path runtime = root.resolve("runtime");
        Path memoryPath = root.resolve("memory");
        Path jobsPath = runtime.resolve("jobs.jsonl");
        SessionTombstoneStore tombstones = new SessionTombstoneStore(runtime.resolve("governance"));
        JsonlMemoryStore memory = new JsonlMemoryStore(
                memoryPath, SCOPE_KEY, Duration.ofSeconds(5), false, tombstones);
        ScopedMemoryStore stores = new ScopedMemoryStore(Map.of(SCOPE_KEY, memory));
        MemoryExtractionJobStore jobs = new MemoryExtractionJobStore(jobsPath);
        PersistentSkillOutbox outbox = new PersistentSkillOutbox(runtime.resolve("skill-outbox.jsonl"));
        MemoryGovernanceService governance = new MemoryGovernanceService(stores, tombstones, jobs, outbox);
        MemoryCandidateSink sink = new MemoryCandidateSink(stores, Map.of(MemoryScope.USER, SCOPE_KEY),
                tombstones, outbox, 1, Clock.systemUTC(), observer);
        return new Fixture(memoryPath, jobsPath, tombstones, memory, stores, jobs, governance, sink);
    }

    private static void assertDeletedSourceIsInvisible(Fixture fixture) throws Exception {
        assertTrue(fixture.tombstones.contains(SESSION_ID));
        assertTrue(fixture.stores.allCurrent().stream().noneMatch(memory -> memory.status() == MemoryStatus.ACTIVE));
        assertTrue(fixture.stores.allCurrent().stream().flatMap(memory -> memory.evidenceSet().stream())
                .noneMatch(evidence -> evidence.sessionId().equals(SESSION_ID)
                        && evidence.status() == EvidenceStatus.ACTIVE));
        var recalled = new LexicalMemoryRetriever(fixture.stores).retrieve(query(), budget());
        assertTrue(recalled.fixed().isEmpty());
        assertTrue(recalled.recalled().isEmpty());
    }

    private static MemoryQuery query() {
        return new MemoryQuery("p", "", "agent", "current-session", "turn", "Chinese names",
                WorkingMemorySnapshot.empty(), List.of(), Set.of(), Set.of(), Set.of(), 4_096);
    }

    private static RetrievalBudget budget() {
        return new RetrievalBudget(2_048, 512, 512, 8, Duration.ofSeconds(2));
    }

    private static AdmissionContext activeAdmission() {
        return new AdmissionContext(Sensitivity.INTERNAL, false,
                true, false, false, false, false, false, false);
    }

    private static String validJson() {
        return """
                {
                  "schemaVersion":"memory-candidate-v1",
                  "sessionId":"session-race",
                  "extractorVersion":"memory-extractor-v1",
                  "candidates":[{
                    "temporaryId":"candidate-1",
                    "proposedScope":"USER",
                    "proposedType":"PREFERENCE",
                    "title":"Language preference",
                    "atomicClaim":"Use Chinese names",
                    "evidenceEventSeqs":[7],
                    "validUntil":null,
                    "confidence":0.9,
                    "procedureCandidate":false
                  }]
                }
                """;
    }

    private record Fixture(
            Path memoryPath,
            Path jobsPath,
            SessionTombstoneStore tombstones,
            JsonlMemoryStore memory,
            ScopedMemoryStore stores,
            MemoryExtractionJobStore jobs,
            MemoryGovernanceService governance,
            MemoryCandidateSink sink) {

        ExtractionJob createJob() throws Exception {
            return jobs.create(SESSION_ID, new ExtractionJobMetadata(
                    "policy-1", "prompt-1", CandidateBatch.CURRENT_SCHEMA_VERSION,
                    LlmMemoryExtractor.EXTRACTOR_VERSION, "model-1", "redaction-1"), 1);
        }

        ExtractionJob currentJob() {
            return jobs.findByIdempotencyKey(ExtractionJob.idempotencyKey(SESSION_ID, "policy-1"))
                    .orElseThrow();
        }

        MemoryRecord onlyRecord() throws Exception {
            assertEquals(1, stores.allCurrent().size());
            return stores.allCurrent().getFirst();
        }

        MemoryExtractionWorker worker(
                com.codepilot.memory.v2.extraction.MemoryExtractor extractor,
                com.codepilot.memory.v2.extraction.AdmissionContextResolver contextResolver) throws Exception {
            SanitizedTrajectory trajectory = new SanitizedTrajectory(
                    SESSION_ID, MAPPER.readTree("[{\"seq\":7}]"),
                    Map.of(7L, EvidenceAuthority.USER), "redaction-1");
            AtomicLong commitSequence = new AtomicLong(100);
            SessionCommitGate gate = (sessionId, append) -> {
                if (tombstones.contains(sessionId)) throw new SessionDeletedException();
                long sequence = commitSequence.incrementAndGet();
                append.append(sequence);
                if (tombstones.contains(sessionId)) throw new SessionDeletedException();
                return sequence;
            };
            return new MemoryExtractionWorker(
                    jobs, tombstones::contains, ignored -> trajectory, extractor,
                    new CandidateJsonParser(), new CandidateValidator(), new MemoryAdmissionPolicy(),
                    contextResolver, sink, gate, Duration.ofSeconds(5), Duration.ZERO);
        }
    }
}
