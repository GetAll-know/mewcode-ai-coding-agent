package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.AppendResult;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryFilter;
import com.codepilot.memory.v2.api.MemoryPage;
import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryStore;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.RetrievalBudget;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistentLexicalIndexTest {
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    @TempDir Path temporary;

    @Test
    void rebuildsFromCurrentProjectionPersistsVersionedTokensAndFiltersMetadata() throws Exception {
        MemoryRecord kept = record("00000000-0000-0000-0000-000000000101", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "事件索引",
                "使用 src/main/MemoryStore.java 处理 ERR_404", null);
        MemoryRecord wrongScope = record("00000000-0000-0000-0000-000000000102", "project-b",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "事件索引", "另一个项目 ERR_404", null);
        MemoryRecord expired = record("00000000-0000-0000-0000-000000000103", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "事件索引", "过期 ERR_404", NOW.minusSeconds(1));
        Path root = temporary.resolve("index");
        var index = new PersistentLexicalIndex(root);

        var rebuilt = index.rebuild(new StubStore(List.of(wrongScope, expired, kept)), Duration.ofSeconds(2));

        assertEquals(3, rebuilt.documentCount());
        var reopened = new PersistentLexicalIndex(root);
        assertFalse(reopened.requiresRebuild());
        assertTrue(reopened.version().contains(DeterministicTokenizer.VERSION));
        var filter = new PersistentLexicalIndex.IndexFilter(
                Set.of(kept.scopeKey()), Set.of(MemoryScope.PROJECT), Set.of(MemoryType.FACT),
                Set.of(MemoryStatus.ACTIVE), Set.of(kept.id(), wrongScope.id(), expired.id()), NOW);
        var result = reopened.search(new DeterministicTokenizer().tokenize("src/main/MemoryStore.java ERR_404"),
                filter, Duration.ofSeconds(2));

        assertEquals(List.of(kept.id()), result.hits().stream()
                .map(PersistentLexicalIndex.SearchHit::id).toList());
        String persisted = Files.readString(root.resolve("lexical-index.json"), StandardCharsets.UTF_8);
        assertFalse(persisted.contains(kept.content()));
        assertFalse(persisted.contains(kept.title()));
        assertFalse(persisted.contains(kept.normalizedKey()));
    }

    @Test
    void corruptIndexDegradesExplicitlyAndCanBeRebuilt() throws Exception {
        Path root = temporary.resolve("corrupt-index");
        MemoryRecord record = record("00000000-0000-0000-0000-000000000111", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "中文检索", "中文二元词片", null);
        var index = new PersistentLexicalIndex(root);
        index.rebuild(List.of(record), Duration.ofSeconds(2));
        Files.writeString(root.resolve("lexical-index.json"), "{broken", StandardCharsets.UTF_8);

        var reopened = new PersistentLexicalIndex(root);
        assertTrue(reopened.requiresRebuild());
        var degraded = reopened.search(List.of("中文"), filter(record), Duration.ofSeconds(1));
        assertEquals("index-corrupt", degraded.degradedReason());

        reopened.rebuild(List.of(record), Duration.ofSeconds(2));
        assertFalse(reopened.requiresRebuild());
        assertEquals(record.id(), reopened.search(List.of("中文"), filter(record),
                Duration.ofSeconds(1)).hits().getFirst().id());
    }

    @Test
    void expiredDeadlineLeavesPreviousAtomicGenerationReadable() throws Exception {
        Path root = temporary.resolve("atomic-index");
        MemoryRecord first = record("00000000-0000-0000-0000-000000000121", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "alpha", "alpha first", null);
        MemoryRecord second = record("00000000-0000-0000-0000-000000000122", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "beta", "beta second", null);
        var index = new PersistentLexicalIndex(root);
        index.rebuild(List.of(first), Duration.ofSeconds(2));

        assertThrows(PersistentLexicalIndex.IndexDeadlineExceededException.class,
                () -> index.rebuild(List.of(first, second), Duration.ZERO));

        var reopened = new PersistentLexicalIndex(root);
        assertEquals(List.of(first.id()), reopened.snapshot().documents().stream()
                .map(PersistentLexicalIndex.IndexedDocument::id).toList());
    }

    @Test
    void staleIndexRebuildsFromAuthoritativeProjectionWithoutLosingNewMemory() throws Exception {
        MemoryRecord old = record("00000000-0000-0000-0000-000000000131", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "旧条目", "unrelated old", null);
        MemoryRecord added = record("00000000-0000-0000-0000-000000000132", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "新增约束", "alpha current projection", null);
        var index = new PersistentLexicalIndex(temporary.resolve("stale-index"));
        index.rebuild(List.of(old), Duration.ofSeconds(2));
        var retriever = new LexicalMemoryRetriever(new StubStore(List.of(old, added)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(),
                new ConservativeTokenEstimator(), null, index);

        var result = retriever.retrieve(query("alpha"),
                new RetrievalBudget(3_000, 800, 500, 8, Duration.ofSeconds(2)));

        assertEquals(added.id(), result.recalled().getFirst().record().id());
        assertEquals("", result.degradedReason());
        assertTrue(index.matchesProjection(List.of(old, added)));
    }

    @Test
    void currentProjectionAllowedIdsPreventTombstonedRecordFromReturning() throws Exception {
        MemoryRecord deleted = record("00000000-0000-0000-0000-000000000141", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "alpha deleted", "alpha deleted source", null);
        MemoryRecord kept = record("00000000-0000-0000-0000-000000000142", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.INTERNAL, "alpha kept", "alpha independent source", null);
        var index = new PersistentLexicalIndex(temporary.resolve("tombstone-index"));
        index.rebuild(List.of(deleted, kept), Duration.ofSeconds(2));
        var filter = new PersistentLexicalIndex.IndexFilter(Set.of(kept.scopeKey()), Set.of(), Set.of(),
                Set.of(MemoryStatus.ACTIVE), Set.of(kept.id()), NOW);

        var result = index.search(List.of("alpha"), filter, Duration.ofSeconds(1));

        assertEquals(List.of(kept.id()), result.hits().stream()
                .map(PersistentLexicalIndex.SearchHit::id).toList());
    }

    @Test
    void unencryptedIndexRejectsSensitiveProjection() throws Exception {
        MemoryRecord sensitive = record("00000000-0000-0000-0000-000000000151", "project-a",
                MemoryStatus.ACTIVE, Sensitivity.SENSITIVE, "secret-shaped", "private detail", null);
        var index = new PersistentLexicalIndex(temporary.resolve("sensitive-index"));

        assertThrows(IllegalArgumentException.class,
                () -> index.rebuild(List.of(sensitive), Duration.ofSeconds(1)));
        assertTrue(index.requiresRebuild());
    }

    private static PersistentLexicalIndex.IndexFilter filter(MemoryRecord record) {
        return new PersistentLexicalIndex.IndexFilter(Set.of(record.scopeKey()), Set.of(), Set.of(),
                Set.of(MemoryStatus.ACTIVE), Set.of(record.id()), NOW);
    }

    private static MemoryQuery query(String text) {
        return new MemoryQuery("profile-a", "project-a", "agent", "session", "turn", text,
                WorkingMemorySnapshot.empty(), List.of(), Set.of(), Set.of(), Set.of(), 10_000);
    }

    private static MemoryRecord record(String id, String projectId, MemoryStatus status,
                                       Sensitivity sensitivity, String title, String content,
                                       Instant validUntil) {
        UUID uuid = UUID.fromString(id);
        var evidence = new EvidenceRef("e-" + id, "session", List.of(1L), "USER_MESSAGE",
                "policy-v1", "", "evidence-" + id, EvidenceStatus.ACTIVE);
        return new MemoryRecord(uuid, 1, MemoryScope.PROJECT,
                "profile:profile-a:project:" + projectId, MemoryType.FACT, status,
                title, content, "key-" + id, 0.8, 0.9, NOW.minusSeconds(60),
                validUntil, NOW.minusSeconds(60), NOW.minusSeconds(60), null, 0,
                List.of(evidence), List.of(), sensitivity, "hash-" + id, Map.of());
    }

    private record StubStore(List<MemoryRecord> records) implements MemoryStore {
        @Override public AppendResult append(MemoryEvent event) { throw new UnsupportedOperationException(); }
        @Override public MemoryPage current(MemoryFilter filter) { return new MemoryPage(records, ""); }
        @Override public List<MemoryEvent> history(UUID memoryId) { return List.of(); }
        @Override public List<MemoryRecord> allCurrent() { return records; }
        @Override public void close() { }
    }
}
