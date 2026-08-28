package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class MemoryEventEnvelopeTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test void canonicalHashDoesNotDependOnPayloadFieldOrder() {
        var first = MAPPER.createObjectNode().put("b", 2).put("a", 1);
        var second = MAPPER.createObjectNode().put("a", 1).put("b", 2);
        Instant time = Instant.parse("2026-08-17T01:00:00Z");
        String one = MemoryEventEnvelope.hash(1, "event", "scope", 1, time, "idem", "Observed", true, first, "");
        String two = MemoryEventEnvelope.hash(1, "event", "scope", 1, time, "idem", "Observed", true, second, "");
        assertEquals(one, two);
    }

    @Test void validationDetectsPayloadTamperingAndUnknownRequiredType() {
        MemoryEvent valid = MemoryEventEnvelope.create("scope", 1, Instant.now(), "idem",
                MemoryEventTypes.FEEDBACK_RECORDED, false, MAPPER.createObjectNode().put("value", 1), "");
        assertDoesNotThrow(() -> MemoryEventEnvelope.validate(valid, "scope", 1, ""));
        MemoryEvent tampered = new MemoryEvent(valid.formatVersion(), valid.eventId(), valid.scopeKey(), valid.sequence(),
                valid.time(), valid.idempotencyKey(), valid.eventType(), valid.ignorable(),
                MAPPER.createObjectNode().put("value", 2), valid.previousHash(), valid.eventHash());
        assertThrows(IllegalArgumentException.class, () -> MemoryEventEnvelope.validate(tampered, "scope", 1, ""));
        MemoryEvent unknown = MemoryEventEnvelope.create("scope", 1, Instant.now(), "other", "FutureMutation", false,
                MAPPER.createObjectNode(), "");
        assertThrows(IllegalArgumentException.class, () -> MemoryEventEnvelope.validate(unknown, "scope", 1, ""));
    }
}
