package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;

import java.time.Instant;

/** Explicit, side-effect-free conversion from durable legacy event JSON to the current envelope. */
public final class MemoryEventFormatConverter {
    private MemoryEventFormatConverter() { }

    public static MemoryEvent convert(JsonNode source, String expectedScope, long expectedSequence,
                                      String expectedPreviousHash) {
        if (source == null || !source.isObject()) throw new IllegalArgumentException("memory event must be an object");
        int version = source.path("formatVersion").asInt(-1);
        return switch (version) {
            case 0 -> legacyV0(source, expectedScope, expectedSequence, expectedPreviousHash);
            case MemoryEventEnvelope.CURRENT_FORMAT_VERSION -> current(source);
            default -> throw new IllegalArgumentException("unsupported memory event format: " + version);
        };
    }

    private static MemoryEvent legacyV0(JsonNode source, String expectedScope, long expectedSequence,
                                        String expectedPreviousHash) {
        String scope = required(source, "scopeKey");
        long sequence = source.path("sequence").asLong(-1);
        if (!scope.equals(expectedScope) || sequence != expectedSequence) {
            throw new IllegalArgumentException("legacy memory event scope or sequence mismatch");
        }
        String eventId = required(source, "eventId");
        Instant time = Instant.parse(required(source, "timestamp"));
        String idempotencyKey = required(source, "idempotencyKey");
        String eventType = required(source, "type");
        boolean ignorable = source.path("optional").asBoolean(false);
        JsonNode payload = source.get("data");
        if (payload == null) throw new IllegalArgumentException("legacy memory event data is required");
        String previousHash = expectedPreviousHash == null ? "" : expectedPreviousHash;
        String eventHash = MemoryEventEnvelope.hash(MemoryEventEnvelope.CURRENT_FORMAT_VERSION,
                eventId, scope, sequence, time, idempotencyKey, eventType, ignorable, payload, previousHash);
        return new MemoryEvent(MemoryEventEnvelope.CURRENT_FORMAT_VERSION, eventId, scope, sequence,
                time, idempotencyKey, eventType, ignorable, payload.deepCopy(), previousHash, eventHash);
    }

    private static MemoryEvent current(JsonNode source) {
        return new MemoryEvent(source.path("formatVersion").asInt(), required(source, "eventId"),
                required(source, "scopeKey"), source.path("sequence").asLong(),
                Instant.parse(required(source, "time")), required(source, "idempotencyKey"),
                required(source, "eventType"), source.path("ignorable").asBoolean(),
                requiredNode(source, "payload"), source.path("previousHash").asText(""),
                required(source, "eventHash"));
    }

    private static JsonNode requiredNode(JsonNode source, String field) {
        JsonNode value = source.get(field);
        if (value == null) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static String required(JsonNode source, String field) {
        String value = source.path(field).asText("");
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
