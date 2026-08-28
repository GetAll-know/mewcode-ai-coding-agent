package com.codepilot.memory.v2.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillOutboxRuntimeTest {
    @TempDir Path temporary;

    @Test
    void dispatchesPersistedPendingItemAndStopsOwnedExecutor() throws Exception {
        Path path = temporary.resolve("outbox.jsonl");
        var original = new PersistentSkillOutbox(path);
        original.enqueue(candidate(), 2);
        var reopened = new PersistentSkillOutbox(path);
        AtomicInteger deliveries = new AtomicInteger();
        var runtime = new SkillOutboxRuntime(reopened, (candidate, key) -> {
            deliveries.incrementAndGet();
            return "stable-receipt";
        }, Duration.ofSeconds(5), Duration.ZERO, Duration.ofHours(1));

        assertEquals(OutboxStatus.DELIVERED, runtime.dispatchNow().orElseThrow().status());
        assertEquals(1, deliveries.get());
        runtime.close();

        assertTrue(runtime.isClosed());
        assertThrows(IllegalStateException.class, runtime::dispatchNow);
        assertThrows(IllegalStateException.class, runtime::dispatchSourceRetractionNow);
        runtime.close();
    }

    private static ProcedureCandidate candidate() {
        return new ProcedureCandidate("candidate-1", "session-1", "profile:test:project:one",
                "extractor-v1", "evidence-hash", List.of(2L),
                "Inspect state before selecting a tool", "maintenance",
                "Stop when state cannot be verified");
    }
}
