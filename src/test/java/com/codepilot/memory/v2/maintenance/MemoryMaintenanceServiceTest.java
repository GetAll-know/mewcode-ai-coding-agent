package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.ScopedMemoryStore;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MemoryMaintenanceServiceTest {
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    @TempDir Path temporary;

    @Test void dryRunDoesNotWriteAndFindsEpisodePastItsRetention() throws Exception {
        try (Fixture fixture = fixture("dry-run")) {
            MemoryRecord episode = record(MemoryType.EPISODE, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(31)), null, Map.of());
            fixture.activate(episode);
            long before = fixture.store.lastSequence();

            MaintenancePlan plan = fixture.service.planArchive();

            assertEquals(before, fixture.store.lastSequence());
            assertEquals(1, plan.actionCount());
            assertEquals(episode.id(), plan.archiveItems().getFirst().memoryId());
            assertEquals(MaintenancePlan.ArchiveReason.INACTIVITY_RETENTION_ELAPSED,
                    plan.archiveItems().getFirst().reason());
            assertEquals(MemoryStatus.ACTIVE, fixture.scoped.require(episode.id()).status());
        }
    }

    @Test void healthDecaysWithoutWritingAnEventOrChangingTheBody() throws Exception {
        try (Fixture fixture = fixture("decay")) {
            MemoryRecord episode = record(MemoryType.EPISODE, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(15)), null, Map.of());
            fixture.activate(episode);
            long before = fixture.store.lastSequence();

            LifecycleAssessment early = fixture.service.assess(episode.id(), NOW.minus(Duration.ofDays(14)));
            LifecycleAssessment late = fixture.service.assess(episode.id(), NOW);

            assertTrue(late.health() < early.health());
            assertEquals(before, fixture.store.lastSequence());
            assertEquals(episode.content(), fixture.scoped.require(episode.id()).content());
        }
    }

    @Test void explicitConfirmationArchivesExpiredEpisodeWithoutDeletingItsBody() throws Exception {
        try (Fixture fixture = fixture("archive")) {
            MemoryRecord episode = record(MemoryType.EPISODE, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(10)), NOW.minusSeconds(1), Map.of());
            fixture.activate(episode);
            MaintenancePlan plan = fixture.service.planArchive();
            MaintenanceConfirmation rejected = new MaintenanceConfirmation(plan.planId(), "tester", "retention", false);
            assertThrows(IllegalArgumentException.class, () -> fixture.service.executeArchive(plan, rejected));
            assertEquals(2, fixture.store.lastSequence());

            var result = fixture.service.executeArchive(plan,
                    new MaintenanceConfirmation(plan.planId(), "tester", "retention", true));

            assertFalse(result.actions().getFirst().duplicate());
            MemoryRecord archived = fixture.scoped.require(episode.id());
            assertEquals(MemoryStatus.ARCHIVED, archived.status());
            assertEquals(episode.content(), archived.content());
            assertEquals(3, fixture.scoped.history(episode.id()).size());
        }
    }

    @Test void archiveAndRestoreRetriesAreIdempotentAndHistoryIsPreserved() throws Exception {
        try (Fixture fixture = fixture("restore")) {
            MemoryRecord episode = record(MemoryType.EPISODE, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(40)), null, Map.of());
            fixture.activate(episode);
            MaintenancePlan plan = fixture.service.planArchive();
            MaintenanceConfirmation confirmation = new MaintenanceConfirmation(plan.planId(), "tester", "retention", true);

            fixture.service.executeArchive(plan, confirmation);
            var archiveRetry = fixture.service.executeArchive(plan, confirmation);
            assertTrue(archiveRetry.actions().getFirst().duplicate());
            assertEquals(3, fixture.store.lastSequence());

            long archivedRevision = fixture.scoped.require(episode.id()).revision();
            var restore = new MemoryMaintenanceService.RestoreCommand("restore-1", episode.id(),
                    archivedRevision, "tester", "needed again", true);
            assertFalse(fixture.service.restore(restore).duplicate());
            assertTrue(fixture.service.restore(restore).duplicate());

            MemoryRecord active = fixture.scoped.require(episode.id());
            assertEquals(MemoryStatus.ACTIVE, active.status());
            assertEquals(4, fixture.scoped.history(episode.id()).size());
            assertEquals(List.of(MemoryEventTypes.CANDIDATE_CREATED, MemoryEventTypes.ACTIVATED,
                            MemoryEventTypes.ARCHIVED, MemoryEventTypes.ACTIVATED),
                    fixture.scoped.history(episode.id()).stream().map(event -> event.eventType()).toList());
        }
    }

    @Test void explicitUserHardPreferenceIsNeverAutomaticallyArchived() throws Exception {
        try (Fixture fixture = fixture("hard-preference")) {
            MemoryRecord preference = record(MemoryType.PREFERENCE, MemoryScope.USER,
                    NOW.minus(Duration.ofDays(400)), NOW.minus(Duration.ofDays(1)),
                    Map.of("hardPreference", "true"));
            fixture.activate(preference);

            MaintenancePlan plan = fixture.service.planArchive();

            assertTrue(plan.archiveItems().isEmpty());
            assertEquals(MemoryStatus.ACTIVE, fixture.scoped.require(preference.id()).status());
            assertEquals(2, fixture.store.lastSequence());
        }
    }

    @Test void mergeRetainsEverySourceAndEvidenceAndRetriesIdempotently() throws Exception {
        try (Fixture fixture = fixture("merge")) {
            MemoryRecord first = record(MemoryType.FACT, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(1)), null, Map.of());
            MemoryRecord second = record(MemoryType.FACT, MemoryScope.PROJECT,
                    NOW.minus(Duration.ofDays(1)), null, Map.of());
            fixture.activate(first); fixture.activate(second);
            long before = fixture.store.lastSequence();

            MergePlan plan = fixture.service.planMerge(Set.of(first.id(), second.id()));

            assertTrue(plan.executable());
            assertEquals(Set.of(first.id(), second.id()), Set.copyOf(plan.sourceMemoryIds()));
            assertEquals(Set.of("e-" + first.id(), "e-" + second.id()), Set.copyOf(plan.retainedEvidenceIds()));
            assertEquals(before, fixture.store.lastSequence());

            var command = new MemoryMaintenanceService.MergeCommand(plan.planId(),
                    "merged fact", "merged body that retains both sources", "tester", "deduplicate", true);
            var result = fixture.service.executeMerge(plan, command);
            var retry = fixture.service.executeMerge(plan, command);

            assertEquals(result.mergedMemoryId(), retry.mergedMemoryId());
            MemoryRecord merged = fixture.scoped.require(result.mergedMemoryId());
            assertEquals(MemoryStatus.ACTIVE, merged.status());
            assertEquals(Set.copyOf(plan.retainedEvidenceIds()), merged.evidenceSet().stream()
                    .map(EvidenceRef::evidenceId).collect(java.util.stream.Collectors.toSet()));
            assertEquals(Set.copyOf(plan.sourceMemoryIds()), merged.relations().stream()
                    .filter(relation -> relation.type() == com.codepilot.memory.v2.api.RelationType.SUPERSEDES)
                    .map(com.codepilot.memory.v2.api.MemoryRelation::targetId)
                    .collect(java.util.stream.Collectors.toSet()));
            assertEquals(MemoryStatus.SUPERSEDED, fixture.scoped.require(first.id()).status());
            assertEquals(MemoryStatus.SUPERSEDED, fixture.scoped.require(second.id()).status());
        }
    }

    @Test void aNewDryRunResumesAfterOneActionWasCommittedBeforeFailure() throws Exception {
        try (Fixture fixture = fixture("resume")) {
            MemoryRecord first = record(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    MemoryType.EPISODE, MemoryScope.PROJECT, NOW.minus(Duration.ofDays(40)), null, Map.of());
            MemoryRecord second = record(UUID.fromString("00000000-0000-0000-0000-000000000002"),
                    MemoryType.EPISODE, MemoryScope.PROJECT, NOW.minus(Duration.ofDays(40)), null, Map.of());
            fixture.activate(first); fixture.activate(second);
            MaintenancePlan stalePlan = fixture.service.planArchive();
            fixture.store.appendEvent("concurrent-use", MemoryEventTypes.USAGE_OBSERVED, false,
                    MemoryEventPayloads.usageObserved(second.id(), "context-1", NOW.minus(Duration.ofDays(35))), NOW.minusSeconds(1));

            assertThrows(IllegalStateException.class, () -> fixture.service.executeArchive(stalePlan,
                    new MaintenanceConfirmation(stalePlan.planId(), "tester", "retention", true)));
            assertEquals(MemoryStatus.ARCHIVED, fixture.scoped.require(first.id()).status());
            assertEquals(MemoryStatus.ACTIVE, fixture.scoped.require(second.id()).status());

            MaintenancePlan resumed = fixture.service.planArchive();
            assertEquals(List.of(second.id()), resumed.archiveItems().stream().map(item -> item.memoryId()).toList());
            fixture.service.executeArchive(resumed,
                    new MaintenanceConfirmation(resumed.planId(), "tester", "resume retention", true));
            assertEquals(MemoryStatus.ARCHIVED, fixture.scoped.require(second.id()).status());
        }
    }

    private Fixture fixture(String name) throws Exception {
        String scopeKey = "profile:test:project:one";
        JsonlMemoryStore store = new JsonlMemoryStore(temporary.resolve(name), scopeKey);
        ScopedMemoryStore scoped = new ScopedMemoryStore(Map.of(scopeKey, store));
        var service = new MemoryMaintenanceService(scoped,
                LifecyclePolicy.defaults(Duration.ofDays(30)), Clock.fixed(NOW, ZoneOffset.UTC));
        return new Fixture(store, scoped, service);
    }

    private static MemoryRecord record(MemoryType type, MemoryScope scope, Instant updatedAt,
                                       Instant validUntil, Map<String, String> metadata) {
        return record(UUID.randomUUID(), type, scope, updatedAt, validUntil, metadata);
    }

    private static MemoryRecord record(UUID id, MemoryType type, MemoryScope scope, Instant updatedAt,
                                       Instant validUntil, Map<String, String> metadata) {
        String scopeKey = "profile:test:project:one";
        Instant validFrom = updatedAt.minus(Duration.ofDays(1));
        EvidenceRef evidence = new EvidenceRef("e-" + id, "session-1", List.of(1L),
                "USER", "p1", "", "evidence-hash-" + id, EvidenceStatus.ACTIVE);
        return new MemoryRecord(id, 1, scope, scopeKey, type, MemoryStatus.CANDIDATE,
                "title", "body that must remain recoverable", "key-" + id, .7, .8,
                validFrom, validUntil, updatedAt.minusSeconds(1), updatedAt, null, 0,
                List.of(evidence), List.of(), Sensitivity.INTERNAL, "content-hash-" + id, metadata);
    }

    private record Fixture(JsonlMemoryStore store, ScopedMemoryStore scoped,
                           MemoryMaintenanceService service) implements AutoCloseable {
        private void activate(MemoryRecord record) throws Exception {
            store.appendEvent("create:" + record.id(), MemoryEventTypes.CANDIDATE_CREATED,
                    false, MemoryEventPayloads.created(record), record.updatedAt());
            store.appendEvent("activate:" + record.id(), MemoryEventTypes.ACTIVATED,
                    false, MemoryEventPayloads.memory(record.id()), record.updatedAt());
        }

        @Override public void close() throws Exception { scoped.close(); }
    }
}
