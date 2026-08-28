package com.codepilot.memory.v2.governance;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SessionDeletionCoordinatorTest {
    @TempDir Path temporary;

    @Test void tombstoneIsIdempotentAndDeletionPreservesIndependentEvidence() throws Exception {
        Path root = temporary.resolve("state");
        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            MemoryRecord record = record();
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false,
                    MemoryEventPayloads.memory(record.id()), Instant.now());
            SessionTombstoneStore tombstones = new SessionTombstoneStore(root);
            SessionDeletionCoordinator coordinator = new SessionDeletionCoordinator(tombstones, store);
            var first = coordinator.delete("deleted-session", "user", "privacy request");
            var second = coordinator.delete("deleted-session", "user", "privacy request");

            assertEquals(first.tombstone().tombstoneId(), second.tombstone().tombstoneId());
            assertEquals(List.of("owned"), first.removedEvidenceIds());
            assertTrue(second.removedEvidenceIds().isEmpty());
            MemoryRecord remaining = store.allCurrent().getFirst();
            assertEquals(MemoryStatus.ACTIVE, remaining.status());
            assertEquals(EvidenceStatus.REMOVED, remaining.evidenceSet().getFirst().status());
            assertEquals(EvidenceStatus.ACTIVE, remaining.evidenceSet().getLast().status());
        }
    }

    @Test void tombstoneOverlayPreventsCrashWindowResurrectionAndStillAllowsPropagation() throws Exception {
        Path memoryRoot = temporary.resolve("memory"); Path runtimeRoot = temporary.resolve("runtime");
        MemoryRecord record = record();
        try (JsonlMemoryStore store = new JsonlMemoryStore(memoryRoot, "scope")) {
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false,
                    MemoryEventPayloads.memory(record.id()), Instant.now());
        }
        SessionTombstoneStore tombstones = new SessionTombstoneStore(runtimeRoot);
        tombstones.markDeleted("deleted-session", "user", "privacy request", 2);

        try (JsonlMemoryStore recovered = new JsonlMemoryStore(memoryRoot, "scope",
                Duration.ofSeconds(5), false, tombstones)) {
            MemoryRecord hidden = recovered.allCurrent().getFirst();
            assertEquals(EvidenceStatus.REMOVED, hidden.evidenceSet().getFirst().status());
            assertEquals(MemoryStatus.ACTIVE, hidden.status(), "independent evidence keeps the memory active");
            var result = new SessionDeletionCoordinator(tombstones, recovered)
                    .delete("deleted-session", "user", "privacy request");
            assertEquals(List.of("owned"), result.removedEvidenceIds());
            assertTrue(recovered.history(record.id()).stream()
                    .anyMatch(event -> event.eventType().equals(MemoryEventTypes.EVIDENCE_REMOVED)));
        }
    }

    private static MemoryRecord record() {
        Instant now = Instant.parse("2026-08-17T00:00:00Z");
        EvidenceRef owned = new EvidenceRef("owned", "deleted-session", List.of(2L), "USER", "p1", "", "h1", EvidenceStatus.ACTIVE);
        EvidenceRef independent = new EvidenceRef("other", "live-session", List.of(3L), "USER", "p1", "", "h2", EvidenceStatus.ACTIVE);
        return new MemoryRecord(UUID.randomUUID(), 1, MemoryScope.PROJECT, "scope", MemoryType.DECISION,
                MemoryStatus.CANDIDATE, "Decision", "Use an append-only store", "storage", .9, .9,
                now, null, now, now, null, 0, List.of(owned, independent), List.of(), Sensitivity.INTERNAL, "content", Map.of());
    }
}
