package com.codepilot.memory.v2.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class JsonlMemoryStoreTest {
    @TempDir Path temporary;

    @Test void lifecycleIsIdempotentAndProjectionRebuildsFromEvents() throws Exception {
        Path root = temporary.resolve("store"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e1", "s1")));
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            var created = store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
            assertFalse(created.duplicate());
            assertTrue(store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now()).duplicate());
            assertThrows(IllegalStateException.class, () -> store.appendEvent("create", "OtherObservation", true,
                    new ObjectMapper().createObjectNode(), Instant.now()));
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(record.id()), Instant.now());
            store.appendEvent("usage", MemoryEventTypes.USAGE_OBSERVED, false,
                    MemoryEventPayloads.usageObserved(record.id(), "context-event-1", Instant.parse("2026-08-17T02:00:00Z")), Instant.now());
            store.appendEvent("usage-again-with-different-key", MemoryEventTypes.USAGE_OBSERVED, false,
                    MemoryEventPayloads.usageObserved(record.id(), "context-event-1", Instant.parse("2026-08-17T02:00:00Z")), Instant.now());
            assertEquals(1, store.allCurrent().getFirst().injectionCount());
            Files.delete(root.resolve("projection.json"));
            assertTrue(store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now()).duplicate());
            assertTrue(Files.isRegularFile(root.resolve("projection.json")), "idempotent retry heals a stale projection");
            store.rebuildProjection();
        }
        try (JsonlMemoryStore reopened = new JsonlMemoryStore(root, "scope")) {
            MemoryRecord rebuilt = reopened.allCurrent().getFirst();
            assertEquals(MemoryStatus.ACTIVE, rebuilt.status()); assertEquals(1, rebuilt.injectionCount());
            assertEquals(4, reopened.lastSequence()); assertTrue(Files.isRegularFile(root.resolve("projection.json")));
        }
    }

    @Test void evidenceRemovalRetractsOnlyAfterLastIndependentEvidence() throws Exception {
        MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e1", "s1"), evidence("e2", "s2")));
        try (JsonlMemoryStore store = new JsonlMemoryStore(temporary.resolve("evidence"), "scope")) {
            store.appendEvent("c", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
            store.appendEvent("a", MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(record.id()), Instant.now());
            store.appendEvent("r1", MemoryEventTypes.EVIDENCE_REMOVED, false,
                    MemoryEventPayloads.evidenceRemoved(record.id(), "e1", "deleted"), Instant.now());
            assertEquals(MemoryStatus.ACTIVE, store.allCurrent().getFirst().status());
            store.appendEvent("r2", MemoryEventTypes.EVIDENCE_REMOVED, false,
                    MemoryEventPayloads.evidenceRemoved(record.id(), "e2", "deleted"), Instant.now());
            assertEquals(MemoryStatus.RETRACTED, store.allCurrent().getFirst().status());
        }
    }

    @Test void recoversOnlyTornFinalLineAndRejectsCompleteCorruption() throws Exception {
        Path root = temporary.resolve("recovery"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e", "s")));
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            store.appendEvent("c", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
        }
        Files.writeString(root.resolve("events.jsonl"), "{\"formatVersion\":1", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        try (JsonlMemoryStore recovered = new JsonlMemoryStore(root, "scope")) {
            assertTrue(recovered.recoveredTornTail()); assertEquals(1, recovered.lastSequence());
        }
        Files.writeString(root.resolve("events.jsonl"), "not-json\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        assertThrows(MemoryStoreCorruptionException.class, () -> new JsonlMemoryStore(root, "scope"));
    }

    @Test void rejectsHashMismatchEvenWhenFinalLineHasNoNewline() throws Exception {
        Path root = temporary.resolve("hash"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e", "s")));
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            store.appendEvent("c", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
        }
        Path events = root.resolve("events.jsonl");
        String text = Files.readString(events, StandardCharsets.UTF_8).stripTrailing();
        var node = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(text);
        node.put("eventHash", "0".repeat(64));
        Files.writeString(events, node.toString(), StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(MemoryStoreCorruptionException.class, () -> new JsonlMemoryStore(root, "scope"));
    }

    @Test void serializesConcurrentWritersWithoutSequenceGaps() throws Exception {
        Path root = temporary.resolve("concurrent");
        try (JsonlMemoryStore one = new JsonlMemoryStore(root, "scope", Duration.ofSeconds(10), false);
             JsonlMemoryStore two = new JsonlMemoryStore(root, "scope", Duration.ofSeconds(10), false)) {
            ExecutorService executor = Executors.newFixedThreadPool(8);
            try {
                ArrayList<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < 40; i++) {
                    int value = i; JsonlMemoryStore target = i % 2 == 0 ? one : two;
                    futures.add(executor.submit(() -> {
                        try { target.appendEvent("observation-" + value, "TestObservation", true,
                                new ObjectMapper().createObjectNode().put("value", value), Instant.now()); }
                        catch (Exception failure) { throw new CompletionException(failure); }
                    }));
                }
                for (Future<?> future : futures) future.get(15, TimeUnit.SECONDS);
            } finally { executor.shutdownNow(); }
            assertEquals(40, one.lastSequence());
        }
        try (JsonlMemoryStore reopened = new JsonlMemoryStore(root, "scope")) { assertEquals(40, reopened.lastSequence()); }
    }

    @Test void rejectsSensitiveMemoryWithoutEncryption() throws Exception {
        try (JsonlMemoryStore store = new JsonlMemoryStore(temporary.resolve("sensitive"), "scope")) {
            MemoryRecord sensitive = record(Sensitivity.SENSITIVE, List.of(evidence("e", "s")));
            assertThrows(IllegalArgumentException.class, () -> store.appendEvent("c", MemoryEventTypes.CANDIDATE_CREATED,
                    false, MemoryEventPayloads.created(sensitive), Instant.now()));
            assertEquals(0, store.lastSequence());
        }
    }

    @Test void refusesPlaintextSensitiveOptIn() {
        assertThrows(IllegalArgumentException.class, () -> new JsonlMemoryStore(
                temporary.resolve("unsafe-sensitive"), "scope", Duration.ofSeconds(5), true));
    }

    @Test void rejectsSecretMaterialEvenWhenCallerLabelsItInternal() throws Exception {
        Instant now = Instant.now();
        MemoryRecord mislabeled = new MemoryRecord(UUID.randomUUID(), 1, MemoryScope.PROJECT, "scope",
                MemoryType.FACT, MemoryStatus.CANDIDATE, "credential", "api_key=sk-abcdefghijklmnop1234",
                "credential", .5, .5, now, null, now, now, null, 0, List.of(evidence("e", "s")),
                List.of(), Sensitivity.INTERNAL, "hash", Map.of());
        try (JsonlMemoryStore store = new JsonlMemoryStore(temporary.resolve("secret-scan"), "scope")) {
            assertThrows(IllegalArgumentException.class, () -> store.appendEvent("create",
                    MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(mislabeled), now));
            assertEquals(0, store.lastSequence());
        }
    }

    @Test void compactionSwitchesGenerationAndRecoversPointerBeforeActiveResetCrash() throws Exception {
        Path root = temporary.resolve("compaction"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e", "s")));
        String generation;
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(record.id()), Instant.now());
            var result = store.compact(); generation = result.generation();
            assertEquals(2, result.lastSequence()); assertEquals(0, Files.size(root.resolve("events.jsonl")));
        }

        // Simulate a crash after pointer switch and before the old active segment was reset.
        Path immutableSegment = root.resolve("generations").resolve(generation).resolve("events.jsonl");
        Files.copy(immutableSegment, root.resolve("events.jsonl"), StandardCopyOption.REPLACE_EXISTING);
        try (JsonlMemoryStore recovered = new JsonlMemoryStore(root, "scope")) {
            assertEquals(2, recovered.lastSequence());
            assertEquals(0, Files.size(root.resolve("events.jsonl")));
            recovered.appendEvent("archive", MemoryEventTypes.ARCHIVED, false, MemoryEventPayloads.memory(record.id()), Instant.now());
            byte[] oldActiveSegment = Files.readAllBytes(root.resolve("events.jsonl"));
            recovered.compact();
            Files.write(root.resolve("events.jsonl"), oldActiveSegment, StandardOpenOption.TRUNCATE_EXISTING);
        }
        try (JsonlMemoryStore reopened = new JsonlMemoryStore(root, "scope")) {
            assertEquals(MemoryStatus.ARCHIVED, reopened.allCurrent().getFirst().status());
            assertEquals(3, reopened.history(record.id()).size());
        }
    }

    @Test void corruptedImmutableGenerationStopsRecovery() throws Exception {
        Path root = temporary.resolve("generation-corrupt"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e", "s")));
        String generation;
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
            generation = store.compact().generation();
        }
        Path segment = root.resolve("generations").resolve(generation).resolve("events.jsonl");
        Files.writeString(segment, "corruption\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        assertThrows(MemoryStoreCorruptionException.class, () -> new JsonlMemoryStore(root, "scope"));
    }

    @Test void onlyVerifiedFeedbackStrengthensProjectionAndReplayIsStable() throws Exception {
        Path root = temporary.resolve("feedback"); MemoryRecord record = record(Sensitivity.INTERNAL, List.of(evidence("e", "s")));
        ObjectMapper mapper = new ObjectMapper();
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(record), Instant.now());
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(record.id()), Instant.now());
            var used = mapper.createObjectNode().put("memoryId", record.id().toString()).put("kind", "USED");
            store.appendEvent("feedback-used", MemoryEventTypes.FEEDBACK_RECORDED, false, used, Instant.now());
            assertFalse(store.allCurrent().getFirst().metadata().containsKey("verifiedFeedback"));
            var confirmed = mapper.createObjectNode().put("memoryId", record.id().toString()).put("kind", "CONFIRMED");
            store.appendEvent("feedback-confirmed", MemoryEventTypes.FEEDBACK_RECORDED, false, confirmed, Instant.now());
            assertTrue(store.appendEvent("feedback-confirmed", MemoryEventTypes.FEEDBACK_RECORDED,
                    false, confirmed, Instant.now()).duplicate());
            var corrected = mapper.createObjectNode().put("memoryId", record.id().toString()).put("kind", "CORRECTED");
            store.appendEvent("feedback-corrected", MemoryEventTypes.FEEDBACK_RECORDED, false, corrected, Instant.now());
            assertEquals("2", store.allCurrent().getFirst().metadata().get("verifiedFeedback"));
        }
        try (JsonlMemoryStore replayed = new JsonlMemoryStore(root, "scope")) {
            assertEquals("2", replayed.allCurrent().getFirst().metadata().get("verifiedFeedback"));
        }
    }

    @Test void rejectedCrossScopeOrStateTransitionDoesNotPoisonTruthSource() throws Exception {
        Path root = temporary.resolve("domain-validation");
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            MemoryRecord forged = new MemoryRecord(UUID.randomUUID(), 1, MemoryScope.PROJECT, "other-scope",
                    MemoryType.CONSTRAINT, MemoryStatus.CANDIDATE, "forged", "forged", "forged", .5, .5,
                    Instant.now(), null, Instant.now(), Instant.now(), null, 0, List.of(evidence("e", "s")),
                    List.of(), Sensitivity.INTERNAL, "hash", Map.of());
            assertThrows(IllegalArgumentException.class, () -> store.appendEvent("forged", MemoryEventTypes.CANDIDATE_CREATED,
                    false, MemoryEventPayloads.created(forged), Instant.now()));
            MemoryRecord valid = record(Sensitivity.INTERNAL, List.of(evidence("e2", "s")));
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false, MemoryEventPayloads.created(valid), Instant.now());
            assertThrows(MemoryStoreCorruptionException.class, () -> store.appendEvent("archive-candidate",
                    MemoryEventTypes.ARCHIVED, false, MemoryEventPayloads.memory(valid.id()), Instant.now()));
            assertEquals(1, store.lastSequence());
        }
        try (JsonlMemoryStore replayed = new JsonlMemoryStore(root, "scope")) { assertEquals(1, replayed.lastSequence()); }
    }

    @Test void startupRemovesOnlyKnownUnreferencedCompactionTemps() throws Exception {
        Path root = temporary.resolve("temp-cleanup");
        try (JsonlMemoryStore ignored = new JsonlMemoryStore(root, "scope")) { }
        Path pending = Files.createDirectory(root.resolve("generations").resolve(".pending-crash"));
        Files.writeString(pending.resolve("events.jsonl"), "partial");
        Files.writeString(root.resolve("projection-crash.tmp"), "partial");
        Files.writeString(root.resolve("unrelated.tmp"), "keep");
        try (JsonlMemoryStore ignored = new JsonlMemoryStore(root, "scope")) {
            assertFalse(Files.exists(pending));
            assertFalse(Files.exists(root.resolve("projection-crash.tmp")));
            assertTrue(Files.exists(root.resolve("unrelated.tmp")));
        }
    }

    static EvidenceRef evidence(String id, String session) {
        return new EvidenceRef(id, session, List.of(1L), "USER", "p1", "model", "eh", EvidenceStatus.ACTIVE);
    }
    static MemoryRecord record(Sensitivity sensitivity, List<EvidenceRef> evidence) {
        Instant now = Instant.parse("2026-08-17T00:00:00Z");
        return new MemoryRecord(UUID.randomUUID(), 1, MemoryScope.PROJECT, "scope", MemoryType.CONSTRAINT,
                MemoryStatus.CANDIDATE, "Use Java 21", "The project uses Java 21", "java-version", .9, .95,
                now, null, now, now, null, 0, evidence, List.of(), sensitivity, "content-hash", Map.of());
    }
}
