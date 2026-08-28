package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.RecallSet;
import com.codepilot.memory.v2.api.RecalledMemory;
import com.codepilot.memory.v2.api.RetrievalBudget;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import com.codepilot.memory.v2.context.MemoryContextRenderer;
import com.codepilot.memory.v2.context.MemoryContextService;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderTokenEstimatorTest {
    @Test void usesExactProviderCountForTheFinalRenderedContext() {
        AtomicInteger calls = new AtomicInteger();
        ExactTokenCounter exact = new ExactTokenCounter() {
            @Override public int count(String text) { calls.incrementAndGet(); return text.length(); }
            @Override public String version() { return "model-x-tokenizer@3"; }
        };
        var estimator = new ProviderTokenEstimator(exact);
        var recalled = new RecalledMemory(record("exact token body"), .8, "lexical", 1, "v1");
        var service = new MemoryContextService((query, budget) ->
                new RecallSet(List.of(), List.of(recalled), 1, "v1", ""),
                (session, turn) -> WorkingMemorySnapshot.empty(), new MemoryContextRenderer(), estimator);

        var context = service.prepare(query(),
                new RetrievalBudget(2_000, 200, 1_000, 8, Duration.ofSeconds(1)));

        assertEquals(context.rendered().length(), context.tokenCount());
        assertTrue(calls.get() >= 3);
        assertTrue(context.policyVersion().contains("model-x-tokenizer@3"));
    }

    @Test void fallsBackConservativelyWhenExactProviderIsUnavailable() {
        var fallback = new ConservativeTokenEstimator();
        var estimator = new ProviderTokenEstimator(text -> {
            throw new IllegalStateException("provider details");
        }, fallback);

        assertEquals(fallback.estimate("中文 and ASCII"), estimator.estimate("中文 and ASCII"));
        assertTrue(estimator.version().contains(ConservativeTokenEstimator.VERSION));
        assertEquals(1, estimator.fallbackCount());
    }

    @Test void exactCounterTimeoutFallsBackWithinItsOwnDeadline() {
        var fallback = new ConservativeTokenEstimator();
        var estimator = new ProviderTokenEstimator(text -> {
            Thread.sleep(5_000);
            return 1;
        }, fallback, Duration.ofMillis(20));
        long started = System.nanoTime();

        int tokens = estimator.estimate("bounded token counting");

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertEquals(fallback.estimate("bounded token counting"), tokens);
        assertEquals(1, estimator.fallbackCount());
        assertTrue(elapsedMillis < 500);
    }

    private MemoryQuery query() {
        return new MemoryQuery("profile", "project", "agent", "session", "turn", "alpha",
                WorkingMemorySnapshot.empty(), List.of(), Set.of(), Set.of(), Set.of(), 10_000);
    }

    private MemoryRecord record(String content) {
        UUID id = UUID.nameUUIDFromBytes(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Instant now = Instant.parse("2026-08-17T00:00:00Z");
        var evidence = new EvidenceRef("e-" + id, "session", List.of(1L), "USER_MESSAGE",
                "v1", "", "evidence-hash", EvidenceStatus.ACTIVE);
        return new MemoryRecord(id, 1, MemoryScope.PROJECT, "profile:profile:project:project",
                MemoryType.FACT, MemoryStatus.ACTIVE, "title", content, "key-" + id, .5, .9,
                now, null, now, now, null, 0, List.of(evidence), List.of(),
                Sensitivity.INTERNAL, "hash-" + id, Map.of());
    }
}
