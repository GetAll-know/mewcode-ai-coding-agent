package com.codepilot.memory.v2.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.extraction.AdmissionContext;
import com.codepilot.memory.v2.extraction.CandidateBatch;
import com.codepilot.memory.v2.extraction.CandidateJsonParser;
import com.codepilot.memory.v2.extraction.CandidateValidator;
import com.codepilot.memory.v2.extraction.EvidenceAuthority;
import com.codepilot.memory.v2.extraction.MemoryAdmissionPolicy;
import com.codepilot.memory.v2.extraction.SanitizedTrajectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryExtractionWorkerTest {
    @TempDir Path tempDir;

    @Test
    void validatesAdmitsAndCommitsUnderSecondCheckGate() throws Exception {
        MemoryExtractionJobStore store = storeWithJob();
        AtomicBoolean gateHeld = new AtomicBoolean();
        AtomicInteger writes = new AtomicInteger();
        MemoryExtractionWorker worker = worker(store, validJson(), (session, append) -> {
            gateHeld.set(true);
            append.append(77);
            gateHeld.set(false);
            return 77;
        }, (candidate, decision, sequence) -> {
            assertTrue(gateHeld.get());
            assertEquals(77, sequence);
            assertEquals("explicit-remember", decision.reasonCode());
            writes.incrementAndGet();
        });

        ExtractionJob result = worker.processNext().orElseThrow();
        assertEquals(ExtractionJobStatus.SUCCEEDED, result.status());
        assertEquals("valid:1", result.validationResult());
        assertEquals(1, writes.get());
    }

    @Test
    void schemaFailureDeadLettersWithoutPersistingModelText() throws Exception {
        MemoryExtractionJobStore store = storeWithJob();
        MemoryExtractionWorker worker = worker(store,
                validJson().replace("\"confidence\":0.9", "\"confidence\":0.9,\"contentHash\":\"forged\""),
                (session, append) -> { throw new AssertionError("commit must not run"); },
                (candidate, decision, sequence) -> { throw new AssertionError("sink must not run"); });

        ExtractionJob result = worker.processNext().orElseThrow();
        assertEquals(ExtractionJobStatus.DEAD_LETTER, result.status());
        assertEquals("rejected:schema-unknown-field", result.validationResult());
        assertEquals("schema-unknown-field", result.errorCode());
    }

    @Test
    void deletionAtSecondCheckSkipsWithoutWriting() throws Exception {
        MemoryExtractionJobStore store = storeWithJob();
        AtomicInteger writes = new AtomicInteger();
        MemoryExtractionWorker worker = worker(store, validJson(),
                (session, append) -> { throw new SessionDeletedException(); },
                (candidate, decision, sequence) -> writes.incrementAndGet());

        ExtractionJob result = worker.processNext().orElseThrow();
        assertEquals(ExtractionJobStatus.SKIPPED, result.status());
        assertEquals("session-deleted", result.errorCode());
        assertEquals(0, writes.get());
    }

    private MemoryExtractionJobStore storeWithJob() throws Exception {
        MemoryExtractionJobStore store = new MemoryExtractionJobStore(tempDir.resolve("jobs-" + System.nanoTime() + ".jsonl"));
        store.create("session-1", new ExtractionJobMetadata(
                "policy-1", "prompt-1", CandidateBatch.CURRENT_SCHEMA_VERSION,
                "extractor-1", "model-1", "redaction-1"), 1);
        return store;
    }

    private static MemoryExtractionWorker worker(
            MemoryExtractionJobStore store,
            String extractorJson,
            SessionCommitGate gate,
            com.codepilot.memory.v2.extraction.CandidateDispositionSink sink) throws Exception {
        SanitizedTrajectory trajectory = new SanitizedTrajectory(
                "session-1", new ObjectMapper().readTree("[{\"seq\":7}]"),
                Map.of(7L, EvidenceAuthority.USER), "redaction-1");
        return new MemoryExtractionWorker(
                store, SessionTombstoneChecker.none(), job -> trajectory, ignored -> extractorJson,
                new CandidateJsonParser(), new CandidateValidator(), new MemoryAdmissionPolicy(),
                ignored -> new AdmissionContext(Sensitivity.INTERNAL, false,
                        true, false, false, false, false, false, false),
                sink, gate, Duration.ofSeconds(5), Duration.ZERO);
    }

    private static String validJson() {
        return """
                {
                  "schemaVersion":"memory-candidate-v1",
                  "sessionId":"session-1",
                  "extractorVersion":"extractor-1",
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
}
