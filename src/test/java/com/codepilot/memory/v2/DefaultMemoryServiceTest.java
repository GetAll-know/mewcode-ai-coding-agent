package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.governance.ManagementAuditStore;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.*;

class DefaultMemoryServiceTest {
    @TempDir Path temporary;

    @Test void explicitWriteDuplicateCorrectionRecallAndRetractionShareOneTruthSource() throws Exception {
        String userKey = "profile:p:user";
        String projectKey = "profile:p:project:project-a";
        var user = new JsonlMemoryStore(temporary.resolve("user"), userKey);
        var project = new JsonlMemoryStore(temporary.resolve("project"), projectKey);
        var stores = new ScopedMemoryStore(Map.of(userKey, user, projectKey, project));
        var service = new DefaultMemoryService(MemoryConfig.defaults(), stores,
                new MemoryContextService(new LexicalMemoryRetriever(stores), WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, userKey, MemoryScope.PROJECT, projectKey),
                Map.of(userKey, new ManagementAuditStore(temporary.resolve("user")),
                        projectKey, new ManagementAuditStore(temporary.resolve("project"))));
        EvidenceRef first = evidence("e-1", "session-1", 1);
        var write = service.remember(new MemoryService.RememberCommand("remember-1",
                MemoryScope.PROJECT, projectKey, MemoryType.CONSTRAINT, "Language rule",
                "Data structure explanations use Chinese terminology", .9, null, first,
                Sensitivity.INTERNAL, Map.of()));
        assertEquals(MemoryStatus.ACTIVE, write.status());

        var duplicate = service.remember(new MemoryService.RememberCommand("remember-2",
                MemoryScope.PROJECT, projectKey, MemoryType.CONSTRAINT, "Collection explanation rule",
                "Data structure explanations use Chinese terminology", .9, null,
                evidence("e-2", "session-2", 2), Sensitivity.INTERNAL, Map.of()));
        assertTrue(duplicate.duplicate());
        assertEquals(2, stores.require(write.memoryId()).evidenceSet().size());

        var context = service.prepareTurn(new MemoryQuery("p", "project-a", "agent", "session-3",
                "turn", "How should data structures be described?", WorkingMemorySnapshot.empty(),
                List.of(), Set.of(), Set.of(), Set.of(), 20_000));
        assertTrue(context.rendered().contains("Chinese terminology"));

        var corrected = service.correct(new MemoryService.CorrectCommand("correct-1", write.memoryId(),
                "Language rule", "数据结构相关说明统一使用中文术语", evidence("e-3", "session-3", 3)));
        assertEquals(MemoryStatus.ACTIVE, corrected.status());
        assertEquals("1", stores.require(corrected.memoryId()).metadata().get("verifiedFeedback"));
        assertEquals(MemoryStatus.SUPERSEDED, stores.require(write.memoryId()).status());
        var correctionRetry = service.correct(new MemoryService.CorrectCommand("correct-1", write.memoryId(),
                "Language rule", "数据结构相关说明统一使用中文术语", evidence("e-3", "session-3", 3)));
        assertEquals(corrected.memoryId(), correctionRetry.memoryId());
        assertEquals("1", stores.require(corrected.memoryId()).metadata().get("verifiedFeedback"));

        var retracted = service.retract(new MemoryService.RetractCommand("retract-1",
                corrected.memoryId(), "obsolete", "tester", true));
        assertEquals(MemoryStatus.RETRACTED, retracted.status());
        stores.close();
    }

    @Test void secretAndSensitiveWritesAreRejectedBeforePersistence() throws Exception {
        String key = "profile:p:user";
        var store = new JsonlMemoryStore(temporary.resolve("security"), key);
        var stores = new ScopedMemoryStore(Map.of(key, store));
        var service = new DefaultMemoryService(MemoryConfig.defaults(), stores,
                new MemoryContextService(new LexicalMemoryRetriever(stores), WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, key),
                Map.of(key, new ManagementAuditStore(temporary.resolve("security"))));
        for (Sensitivity sensitivity : List.of(Sensitivity.SECRET, Sensitivity.SENSITIVE)) {
            assertThrows(IllegalArgumentException.class, () -> service.remember(
                    new MemoryService.RememberCommand("security-" + sensitivity,
                            MemoryScope.USER, key, MemoryType.PREFERENCE, "secret", "value", .5,
                            null, evidence("e-" + sensitivity, "session", 1), sensitivity, Map.of())));
        }
        assertTrue(stores.allCurrent().isEmpty());
        stores.close();
    }

    @Test void sensitiveWriteRequiresBothConfigurationAndEncryptedStoreCapability() throws Exception {
        String key = "profile:p:user";
        var encryption = new AesGcmMemoryEncryptionProvider("key-1", Map.of("key-1",
                new SecretKeySpec(new byte[32], "AES")));
        var store = new JsonlMemoryStore(temporary.resolve("encrypted-sensitive"), key,
                java.time.Duration.ofSeconds(5), encryption,
                com.codepilot.memory.v2.store.DeletedSessionSource.empty());
        var stores = new ScopedMemoryStore(Map.of(key, store));
        var defaults = MemoryConfig.defaults();
        var config = new MemoryConfig(true, false, defaults.autoActivateProjectDecisions(),
                defaults.requireConfirmationForUserMemory(), defaults.retrievalMode(),
                defaults.maxInjectedTokens(), defaults.maxInjectedItems(), defaults.fixedContextTokens(),
                defaults.recallDeadline(), defaults.workerCount(), defaults.maxRetries(), defaults.retryBackoff(),
                defaults.episodeRetentionDays(), defaults.checkpointRetentionDays(), defaults.auditRetentionDays(),
                defaults.modelRerankEnabled(), true, defaults.worktreeMemoryIsolation());
        var service = new DefaultMemoryService(config, stores,
                new MemoryContextService(new LexicalMemoryRetriever(stores, true), WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, key),
                Map.of(key, new ManagementAuditStore(temporary.resolve("encrypted-sensitive"))), true);

        var result = service.remember(new MemoryService.RememberCommand("sensitive-encrypted",
                MemoryScope.USER, key, MemoryType.PREFERENCE, "private preference", "private value", .7,
                null, evidence("e-sensitive", "session", 1), Sensitivity.SENSITIVE, Map.of()));

        assertEquals(MemoryStatus.ACTIVE, result.status());
        assertEquals(Sensitivity.SENSITIVE, stores.require(result.memoryId()).sensitivity());
        var context = service.prepareTurn(new MemoryQuery("p", "project", "agent", "session", "turn",
                "private preference value", WorkingMemorySnapshot.empty(), List.of(), Set.of(), Set.of(), Set.of(),
                8_000, 32_000));
        assertTrue(context.memoryIds().contains(result.memoryId()));
        assertFalse(java.nio.file.Files.readString(temporary.resolve("encrypted-sensitive/events.jsonl"))
                .contains("private value"));
        stores.close();
    }

    @Test void turnBudgetUsesEightPercentAndTwelvePercentAfterCompaction() throws Exception {
        String key = "profile:p:user";
        var store = new JsonlMemoryStore(temporary.resolve("budget"), key);
        var stores = new ScopedMemoryStore(Map.of(key, store));
        var observed = new AtomicReference<RetrievalBudget>();
        MemoryRetriever retriever = (query, budget) -> {
            observed.set(budget);
            return RecallSet.empty("capture-budget");
        };
        var service = new DefaultMemoryService(MemoryConfig.defaults(), stores,
                new MemoryContextService(retriever, WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, key),
                Map.of(key, new ManagementAuditStore(temporary.resolve("budget"))));

        service.prepareTurn(new MemoryQuery("p", "project", "agent", "session", "turn-1", "query",
                WorkingMemorySnapshot.empty(), List.of(), Set.of(), Set.of(), Set.of(), 20_000, 10_000));
        int ordinary = observed.get().totalTokens();
        assertTrue(ordinary <= 800);

        var compacted = new WorkingMemorySnapshot("resume", List.of(), List.of(), List.of(), Map.of(), true);
        service.prepareTurn(new MemoryQuery("p", "project", "agent", "session", "turn-2", "query",
                compacted, List.of(), Set.of(), Set.of(), Set.of(), 20_000, 10_000));
        int afterCompaction = observed.get().totalTokens();
        assertTrue(afterCompaction <= 1_200);
        assertTrue(afterCompaction > ordinary);
        stores.close();
    }

    @Test void unattributedTaskSuccessRecordsCooccurrenceWithoutReinforcement() throws Exception {
        String key = "profile:p:user";
        var store = new JsonlMemoryStore(temporary.resolve("cooccurrence"), key);
        var stores = new ScopedMemoryStore(Map.of(key, store));
        var service = new DefaultMemoryService(MemoryConfig.defaults(), stores,
                new MemoryContextService(new LexicalMemoryRetriever(stores), WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, key),
                Map.of(key, new ManagementAuditStore(temporary.resolve("cooccurrence"))));
        var write = service.remember(new MemoryService.RememberCommand("cooccurrence-memory",
                MemoryScope.USER, key, MemoryType.PREFERENCE, "output style", "use concise output", .7,
                null, evidence("e-cooccurrence", "session-source", 1), Sensitivity.INTERNAL, Map.of()));
        MemoryRecord before = stores.require(write.memoryId());

        var observation = new MemoryService.RecallFeedback("session-task:9", "session-task",
                Set.of(write.memoryId()), MemoryService.FeedbackKind.CO_OCCURRED);
        service.feedback(observation);
        service.feedback(observation);

        MemoryRecord after = stores.require(write.memoryId());
        assertEquals(before.revision(), after.revision());
        assertEquals(before.confidence(), after.confidence());
        assertEquals(before.metadata(), after.metadata());
        assertEquals(1, stores.history(write.memoryId()).stream()
                .filter(event -> event.eventType().equals(
                        com.codepilot.memory.v2.model.MemoryEventTypes.TASK_COOCCURRENCE_OBSERVED))
                .count());
        stores.close();
    }

    private static EvidenceRef evidence(String id, String session, long sequence) {
        return new EvidenceRef(id, session, List.of(sequence), "USER", "test-v1", "",
                "hash-" + id, EvidenceStatus.ACTIVE);
    }
}
