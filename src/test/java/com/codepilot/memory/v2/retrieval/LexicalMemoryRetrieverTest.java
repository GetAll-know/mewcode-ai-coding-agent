package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.AppendResult;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryFilter;
import com.codepilot.memory.v2.api.MemoryPage;
import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryRelation;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryStore;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.RelationType;
import com.codepilot.memory.v2.api.RetrievalBudget;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.api.ToolActivity;
import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import org.junit.jupiter.api.Test;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

class LexicalMemoryRetrieverTest {
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    private static final RetrievalBudget BUDGET = new RetrievalBudget(3_000, 800, 500, 8, Duration.ofSeconds(2));

    @Test void retrievesChineseCodeAndExactPathDeterministically() {
        var path = record("00000000-0000-0000-0000-000000000001", MemoryScope.PROJECT, "project-a",
                MemoryType.DECISION, "存储位置", "事件仓位于 src/main/MemoryStore.java", "event-store", 0.8, NOW, null);
        var chinese = record("00000000-0000-0000-0000-000000000002", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "检索规则", "中文记忆采用单字和二元词片检索", "chinese-retrieval", 0.7, NOW, null);
        var unrelated = record("00000000-0000-0000-0000-000000000003", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "构建", "使用离线构建缓存", "build-cache", 0.9, NOW, null);
        var retriever = retriever(List.of(unrelated, chinese, path));

        var query = query("请检查 src/main/MemoryStore.java 的中文记忆", Set.of(), Set.of(), Set.of());
        var first = retriever.retrieve(query, BUDGET);
        var second = retriever.retrieve(query, BUDGET);

        assertEquals(first, second);
        assertEquals(path.id(), first.recalled().getFirst().record().id());
        assertTrue(first.recalled().stream().anyMatch(item -> item.record().id().equals(chinese.id())));
        assertFalse(first.recalled().stream().anyMatch(item -> item.record().id().equals(unrelated.id())));
        assertTrue(first.policyVersion().contains(RetrievalPolicy.VERSION));
    }

    @Test void filtersScopeExpiryConflictVisibleSourceAndAlreadyInjected() {
        var kept = record("00000000-0000-0000-0000-000000000010", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha memory target", "alpha-kept", 0.5, NOW, null);
        var wrongProject = record("00000000-0000-0000-0000-000000000011", MemoryScope.PROJECT, "project-b",
                MemoryType.FACT, "目标", "alpha other project", "alpha-other", 0.5, NOW, null);
        var expired = record("00000000-0000-0000-0000-000000000012", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha expired", "alpha-expired", 0.5, NOW.minusSeconds(10_000), NOW.minusSeconds(1));
        var visible = record("00000000-0000-0000-0000-000000000013", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha visible", "alpha-visible", 0.5, NOW, null);
        var injected = record("00000000-0000-0000-0000-000000000014", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha injected", "alpha-injected", 0.5, NOW, null);
        var conflictTarget = record("00000000-0000-0000-0000-000000000015", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha conflict target", "alpha-conflict-target", 0.5, NOW, null);
        var conflict = withRelations(record("00000000-0000-0000-0000-000000000016", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "目标", "alpha conflict", "alpha-conflict", 0.5, NOW, null),
                List.of(new MemoryRelation(RelationType.CONTRADICTS, conflictTarget.id())));
        var retriever = retriever(List.of(wrongProject, expired, visible, injected, conflict, conflictTarget, kept));

        var result = retriever.retrieve(query("alpha", Set.of(injected.id()), Set.of(visible.contentHash()),
                Set.of(conflictTarget.normalizedKey())), BUDGET);

        assertEquals(List.of(kept.id()), result.recalled().stream().map(item -> item.record().id()).toList());
    }

    @Test void fixedConstraintsAndRecallUseSeparateBudgetsAndNeverCutAnItem() {
        var fixed = withMetadata(record("00000000-0000-0000-0000-000000000020", MemoryScope.PROJECT, "project-a",
                MemoryType.CONSTRAINT, "固定约束", "所有解释必须使用中文", "language-rule", 1, NOW, null), Map.of("fixed", "true"));
        var huge = record("00000000-0000-0000-0000-000000000021", MemoryScope.PROJECT, "project-a",
                MemoryType.FEEDBACK, "超长纠错", "alpha ".repeat(2_000), "huge", 1, NOW, null);
        var small = record("00000000-0000-0000-0000-000000000022", MemoryScope.PROJECT, "project-a",
                MemoryType.DECISION, "小条目", "alpha 使用事件仓", "small", 0.6, NOW, null);
        var result = retriever(List.of(huge, small, fixed)).retrieve(query("alpha", Set.of(), Set.of(), Set.of()),
                new RetrievalBudget(500, 220, 180, 3, Duration.ofSeconds(2)));

        assertEquals(List.of(fixed.id()), result.fixed().stream().map(item -> item.record().id()).toList());
        assertEquals(List.of(small.id()), result.recalled().stream().map(item -> item.record().id()).toList());
        assertFalse(result.recalled().stream().anyMatch(item -> item.record().id().equals(huge.id())));
        assertTrue(result.tokenCount() <= 500);
    }

    @Test void projectConstraintAuthorityPrecedesUserPreferenceRegardlessOfScore() {
        var project = record("00000000-0000-0000-0000-000000000023", MemoryScope.PROJECT, "project-a",
                MemoryType.CONSTRAINT, "project rule", "project constraint", "project-rule", .8, NOW, null);
        var user = record("00000000-0000-0000-0000-000000000024", MemoryScope.USER, "profile-a",
                MemoryType.PREFERENCE, "user preference", "user preference", "user-rule", 1, NOW, null);

        var result = retriever(List.of(user, project)).retrieve(
                query("unrelated query", Set.of(), Set.of(), Set.of()), BUDGET);

        assertEquals(List.of(project.id(), user.id()),
                result.fixed().stream().map(item -> item.record().id()).toList());
    }

    @Test void recentToolNamesParticipateInRecall() {
        var toolMemory = record("00000000-0000-0000-0000-000000000030", MemoryScope.USER, "profile-a",
                MemoryType.FACT, "工具故障", "ReadFile 失败时检查文件编码", "read-file-error", 0.5, NOW, null);
        var query = new MemoryQuery("profile-a", "project-a", "agent", "session", "turn", "如何处理",
                WorkingMemorySnapshot.empty(), List.of(new ToolActivity("ReadFile", false)), Set.of(), Set.of(), Set.of(), 10_000);

        assertEquals(toolMemory.id(), retriever(List.of(toolMemory)).retrieve(query, BUDGET)
                .recalled().getFirst().record().id());
    }

    @Test void optionalVectorRouteCanRecallAndFailureFallsBackToLexical() {
        var semantic = record("00000000-0000-0000-0000-000000000040", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "完全无关字面", "没有共享词元", "semantic", 0.5, NOW, null);
        var vectorRetriever = new LexicalMemoryRetriever(new StubStore(List.of(semantic)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(), new ConservativeTokenEstimator(),
                (query, candidates, remaining) -> Map.of(semantic.id(), 0.95));

        var semanticResult = vectorRetriever.retrieve(query("different vocabulary", Set.of(), Set.of(), Set.of()), BUDGET);
        assertEquals(semantic.id(), semanticResult.recalled().getFirst().record().id());
        assertEquals("vector", semanticResult.recalled().getFirst().route());

        var lexical = record("00000000-0000-0000-0000-000000000041", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha lexical fallback", "lexical", 0.5, NOW, null);
        var failingRetriever = new LexicalMemoryRetriever(new StubStore(List.of(lexical)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(), new ConservativeTokenEstimator(),
                (query, candidates, remaining) -> { throw new IllegalStateException("provider details"); });

        var fallback = failingRetriever.retrieve(query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);
        assertEquals(lexical.id(), fallback.recalled().getFirst().record().id());
        assertEquals("vector-unavailable", fallback.degradedReason());
    }

    @Test void oneSidedActiveConflictHidesBothRecords() {
        var target = record("00000000-0000-0000-0000-000000000050", MemoryScope.PROJECT, "project-a",
                MemoryType.DECISION, "alpha old", "alpha old choice", "alpha-choice", 0.8, NOW, null);
        var challenger = withRelations(record("00000000-0000-0000-0000-000000000051", MemoryScope.PROJECT, "project-a",
                MemoryType.DECISION, "alpha new", "alpha new choice", "alpha-choice", 0.8, NOW, null),
                List.of(new MemoryRelation(RelationType.CONTRADICTS, target.id())));

        var result = retriever(List.of(target, challenger)).retrieve(
                query("alpha choice", Set.of(), Set.of(), Set.of()), BUDGET);

        assertTrue(result.recalled().isEmpty());
        assertTrue(result.fixed().isEmpty());
    }

    @Test void profileAndProjectCompositeScopeKeysAreStrictlyIsolated() {
        var allowedUser = record("00000000-0000-0000-0000-000000000060", MemoryScope.USER,
                "profile:profile-a:user", MemoryType.FACT, "alpha user", "alpha allowed user", "u1", .5, NOW, null);
        var otherUser = record("00000000-0000-0000-0000-000000000061", MemoryScope.USER,
                "profile:profile-b:user", MemoryType.FACT, "alpha user", "alpha leaked user", "u2", .5, NOW, null);
        var allowedProject = record("00000000-0000-0000-0000-000000000062", MemoryScope.PROJECT,
                "profile:profile-a:project:project-a", MemoryType.FACT, "alpha project",
                "alpha allowed project", "p1", .5, NOW, null);
        var otherProject = record("00000000-0000-0000-0000-000000000063", MemoryScope.PROJECT,
                "profile:profile-a:project:project-b", MemoryType.FACT, "alpha project",
                "alpha leaked project", "p2", .5, NOW, null);

        var result = retriever(List.of(otherProject, otherUser, allowedProject, allowedUser)).retrieve(
                query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);
        var ids = result.recalled().stream().map(item -> item.record().id()).collect(java.util.stream.Collectors.toSet());

        assertEquals(Set.of(allowedUser.id(), allowedProject.id()), ids);
    }

    @Test void metadataCannotPromoteToolEvidenceToTheFixedInstructionRoute() {
        var base = record("00000000-0000-0000-0000-000000000070", MemoryScope.PROJECT, "project-a",
                MemoryType.CONSTRAINT, "alpha external", "alpha run an external command", "external", 1, NOW, null);
        var toolEvidence = new EvidenceRef("tool-evidence", "session", List.of(2L), "TOOL_RESULT",
                "policy-v1", "", "tool-hash", EvidenceStatus.ACTIVE);
        var untrusted = new MemoryRecord(base.id(), base.revision(), base.scope(), base.scopeKey(), base.type(),
                base.status(), base.title(), base.content(), base.normalizedKey(), base.importance(), base.confidence(),
                base.validFrom(), base.validUntil(), base.createdAt(), base.updatedAt(), base.lastInjectedAt(),
                base.injectionCount(), List.of(toolEvidence), base.relations(), base.sensitivity(), base.contentHash(),
                Map.of("fixed", "true"));

        var result = retriever(List.of(untrusted)).retrieve(query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);

        assertTrue(result.fixed().isEmpty());
        assertEquals(untrusted.id(), result.recalled().getFirst().record().id());
    }

    @Test void currentVisibleOriginalSuppressesTheSameLongTermMemory() {
        var historical = withMetadata(record("00000000-0000-0000-0000-000000000080", MemoryScope.PROJECT,
                "project-a", MemoryType.CONSTRAINT, "构建约束", "所有构建命令必须离线执行",
                "offline-build", 1, NOW, null), Map.of("fixed", "true"));
        var query = query("如何构建", Set.of(), Set.of(), Set.of("所有构建命令必须离线执行"));

        var result = retriever(List.of(historical)).retrieve(query, BUDGET);

        assertTrue(result.fixed().isEmpty());
        assertTrue(result.recalled().isEmpty());
    }

    @Test void optionalModelRerankerChangesOnlyEligibleCandidateOrder() {
        var first = record("00000000-0000-0000-0000-000000000090", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha same", "same-a", .5, NOW, null);
        var second = record("00000000-0000-0000-0000-000000000091", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha same", "same-b", .5, NOW, null);
        ModelRerankProvider reranker = (query, candidates, deadline) ->
                Map.of(first.id(), 0.0, second.id(), 1.0);
        var retriever = new LexicalMemoryRetriever(new StubStore(List.of(first, second)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(),
                new ConservativeTokenEstimator(), null, null, reranker, Duration.ofMillis(100));

        var result = retriever.retrieve(query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);

        assertEquals(second.id(), result.recalled().getFirst().record().id());
        assertTrue(result.recalled().getFirst().route().contains("model-rerank"));
        assertTrue(result.policyVersion().contains("model-rerank-v1"));
    }

    @Test void modelRerankTimeoutKeepsLocalOrderAndReturnsLowSensitivityReason() {
        var first = record("00000000-0000-0000-0000-000000000092", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha same", "same-a", .5, NOW, null);
        var second = record("00000000-0000-0000-0000-000000000093", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha same", "same-b", .5, NOW, null);
        ModelRerankProvider slow = (query, candidates, deadline) -> {
            Thread.sleep(5_000);
            return Map.of(second.id(), 1.0);
        };
        var retriever = new LexicalMemoryRetriever(new StubStore(List.of(first, second)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(),
                new ConservativeTokenEstimator(), null, null, slow, Duration.ofMillis(20));
        long started = System.nanoTime();

        var result = retriever.retrieve(query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertEquals(first.id(), result.recalled().getFirst().record().id());
        assertEquals("rerank-timeout", result.degradedReason());
        assertTrue(elapsedMillis < 500, "rerank sub-deadline must bound provider latency");
    }

    @Test void invalidModelRerankOutputFallsBackWithoutAcceptingUnknownIds() {
        var first = record("00000000-0000-0000-0000-000000000094", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha first", "first", .5, NOW, null);
        var second = record("00000000-0000-0000-0000-000000000095", MemoryScope.PROJECT, "project-a",
                MemoryType.FACT, "alpha", "alpha second", "second", .5, NOW, null);
        ModelRerankProvider invalid = (query, candidates, deadline) ->
                Map.of(UUID.fromString("00000000-0000-0000-0000-000000000099"), 1.0);
        var retriever = new LexicalMemoryRetriever(new StubStore(List.of(first, second)),
                Clock.fixed(NOW, ZoneOffset.UTC), new DeterministicTokenizer(),
                new ConservativeTokenEstimator(), null, null, invalid, Duration.ofMillis(100));

        var result = retriever.retrieve(query("alpha", Set.of(), Set.of(), Set.of()), BUDGET);

        assertEquals("rerank-invalid-result", result.degradedReason());
        assertEquals(Set.of(first.id(), second.id()), result.recalled().stream()
                .map(item -> item.record().id()).collect(java.util.stream.Collectors.toSet()));
    }

    @Test void totalRecallDeadlineBoundsASlowStore() {
        MemoryStore slowStore = new MemoryStore() {
            @Override public AppendResult append(MemoryEvent event) { throw new UnsupportedOperationException(); }
            @Override public MemoryPage current(MemoryFilter filter) { return new MemoryPage(List.of(), ""); }
            @Override public List<MemoryEvent> history(UUID memoryId) { return List.of(); }
            @Override public List<MemoryRecord> allCurrent() throws Exception {
                Thread.sleep(5_000);
                return List.of();
            }
            @Override public void close() { }
        };
        var retriever = new LexicalMemoryRetriever(slowStore);
        long started = System.nanoTime();

        var result = retriever.retrieve(query("alpha", Set.of(), Set.of(), Set.of()),
                new RetrievalBudget(500, 100, 200, 4, Duration.ofMillis(30)));

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertEquals("deadline-exceeded", result.degradedReason());
        assertTrue(elapsedMillis < 500, "the caller must not wait for a slow store");
    }

    @Test void localRecallP95StaysWithinTheOfflineGate() {
        var records = new java.util.ArrayList<MemoryRecord>();
        for (int index = 1; index <= 300; index++) {
            String id = "00000000-0000-0000-0001-" + String.format("%012d", index);
            records.add(record(id, MemoryScope.PROJECT, "project-a", MemoryType.FACT,
                    "alpha item " + index, "alpha deterministic local retrieval " + index,
                    "alpha-" + index, .5, NOW, null));
        }
        var retriever = retriever(records);
        var performanceBudget = new RetrievalBudget(3_000, 800, 500, 8, Duration.ofSeconds(2));
        retriever.retrieve(query("alpha 150", Set.of(), Set.of(), Set.of()), performanceBudget);
        long[] elapsed = new long[25];
        for (int index = 0; index < elapsed.length; index++) {
            long started = System.nanoTime();
            var result = retriever.retrieve(query("alpha 150", Set.of(), Set.of(), Set.of()), performanceBudget);
            elapsed[index] = Duration.ofNanos(System.nanoTime() - started).toMillis();
            assertFalse(result.degraded());
        }
        java.util.Arrays.sort(elapsed);
        long p95 = elapsed[(int) Math.ceil(elapsed.length * .95) - 1];
        System.out.println("memory-local-recall-p95-ms=" + p95 + ",candidates=300,runs=25");

        assertTrue(p95 < 750, "local recall p95 was " + p95 + " ms");
    }

    private LexicalMemoryRetriever retriever(List<MemoryRecord> records) {
        return new LexicalMemoryRetriever(new StubStore(records), Clock.fixed(NOW, ZoneOffset.UTC),
                new DeterministicTokenizer(), new ConservativeTokenEstimator());
    }

    private MemoryQuery query(String text, Set<UUID> injected, Set<String> hashes, Set<String> keys) {
        return new MemoryQuery("profile-a", "project-a", "agent", "session", "turn", text,
                WorkingMemorySnapshot.empty(), List.of(), injected, hashes, keys, 10_000);
    }

    private MemoryRecord record(String id, MemoryScope scope, String scopeKey, MemoryType type,
                                String title, String content, String key, double importance,
                                Instant validFrom, Instant validUntil) {
        var evidence = new EvidenceRef("e-" + id, "session", List.of(1L), "USER_MESSAGE",
                "policy-v1", "", "evidence-hash-" + id, EvidenceStatus.ACTIVE);
        if (!scopeKey.startsWith("profile:")) {
            scopeKey = scope == MemoryScope.USER ? "profile:" + scopeKey + ":user"
                    : "profile:profile-a:project:" + scopeKey;
        }
        return new MemoryRecord(UUID.fromString(id), 1, scope, scopeKey, type, MemoryStatus.ACTIVE,
                title, content, key, importance, 0.9, validFrom, validUntil, validFrom, validFrom,
                null, 0, List.of(evidence), List.of(), Sensitivity.INTERNAL, "hash-" + id, Map.of());
    }

    private MemoryRecord withRelations(MemoryRecord record, List<MemoryRelation> relations) {
        return new MemoryRecord(record.id(), record.revision(), record.scope(), record.scopeKey(), record.type(),
                record.status(), record.title(), record.content(), record.normalizedKey(), record.importance(),
                record.confidence(), record.validFrom(), record.validUntil(), record.createdAt(), record.updatedAt(),
                record.lastInjectedAt(), record.injectionCount(), record.evidenceSet(), relations,
                record.sensitivity(), record.contentHash(), record.metadata());
    }

    private MemoryRecord withMetadata(MemoryRecord record, Map<String, String> metadata) {
        return new MemoryRecord(record.id(), record.revision(), record.scope(), record.scopeKey(), record.type(),
                record.status(), record.title(), record.content(), record.normalizedKey(), record.importance(),
                record.confidence(), record.validFrom(), record.validUntil(), record.createdAt(), record.updatedAt(),
                record.lastInjectedAt(), record.injectionCount(), record.evidenceSet(), record.relations(),
                record.sensitivity(), record.contentHash(), metadata);
    }

    private record StubStore(List<MemoryRecord> records) implements MemoryStore {
        @Override public AppendResult append(MemoryEvent event) { throw new UnsupportedOperationException(); }
        @Override public MemoryPage current(MemoryFilter filter) { return new MemoryPage(records, ""); }
        @Override public List<MemoryEvent> history(UUID memoryId) { return List.of(); }
        @Override public List<MemoryRecord> allCurrent() { return records; }
        @Override public void close() { }
    }
}
