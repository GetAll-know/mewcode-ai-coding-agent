package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/** Stable construction and validation for the version-one event envelope. */
public final class MemoryEventEnvelope {
    public static final int CURRENT_FORMAT_VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MemoryEventEnvelope() {}

    public static MemoryEvent create(String scopeKey, long sequence, Instant time,
                                     String idempotencyKey, String eventType, boolean ignorable,
                                     JsonNode payload, String previousHash) {
        String eventId = UUID.randomUUID().toString();
        String hash = hash(CURRENT_FORMAT_VERSION, eventId, scopeKey, sequence, time,
                idempotencyKey, eventType, ignorable, payload, previousHash == null ? "" : previousHash);
        return new MemoryEvent(CURRENT_FORMAT_VERSION, eventId, scopeKey, sequence, time,
                idempotencyKey, eventType, ignorable, payload.deepCopy(),
                previousHash == null ? "" : previousHash, hash);
    }

    public static void validate(MemoryEvent event, String expectedScope, long expectedSequence,
                                String expectedPreviousHash) {
        if (event.formatVersion() != CURRENT_FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported memory event format: " + event.formatVersion());
        }
        if (!event.scopeKey().equals(expectedScope)) {
            throw new IllegalArgumentException("scope mismatch: " + event.scopeKey());
        }
        if (event.sequence() != expectedSequence) {
            throw new IllegalArgumentException("sequence mismatch: expected " + expectedSequence
                    + " but was " + event.sequence());
        }
        String previous = expectedPreviousHash == null ? "" : expectedPreviousHash;
        if (!event.previousHash().equals(previous)) {
            throw new IllegalArgumentException("previous hash mismatch at sequence " + event.sequence());
        }
        if (!MemoryEventTypes.isKnown(event.eventType()) && !event.ignorable()) {
            throw new IllegalArgumentException("unknown required memory event: " + event.eventType());
        }
        String actual = hash(event.formatVersion(), event.eventId(), event.scopeKey(), event.sequence(),
                event.time(), event.idempotencyKey(), event.eventType(), event.ignorable(),
                event.payload(), event.previousHash());
        if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII),
                event.eventHash().getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("event hash mismatch at sequence " + event.sequence());
        }
    }

    public static String hash(int formatVersion, String eventId, String scopeKey, long sequence,
                              Instant time, String idempotencyKey, String eventType,
                              boolean ignorable, JsonNode payload, String previousHash) {
        ObjectNode value = MAPPER.createObjectNode();
        value.put("formatVersion", formatVersion);
        value.put("eventId", eventId);
        value.put("scopeKey", scopeKey);
        value.put("sequence", sequence);
        value.put("time", time.toString());
        value.put("idempotencyKey", idempotencyKey);
        value.put("eventType", eventType);
        value.put("ignorable", ignorable);
        value.set("payload", canonical(payload));
        value.put("previousHash", previousHash == null ? "" : previousHash);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(MAPPER.writeValueAsBytes(value)));
        } catch (Exception failure) {
            throw new IllegalStateException("cannot hash memory event", failure);
        }
    }

    /** Compares payload values after stable serialization, including numeric nodes retyped by JSON reload. */
    public static boolean payloadEquals(JsonNode left, JsonNode right) {
        if (left == null || right == null) return left == right;
        try {
            byte[] leftBytes = MAPPER.writeValueAsBytes(canonical(left));
            byte[] rightBytes = MAPPER.writeValueAsBytes(canonical(right));
            return MessageDigest.isEqual(leftBytes, rightBytes);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot compare memory event payloads", failure);
        }
    }

    private static JsonNode canonical(JsonNode source) {
        if (source.isObject()) {
            ObjectNode result = MAPPER.createObjectNode();
            ArrayList<Map.Entry<String, JsonNode>> fields = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> iterator = source.fields();
            iterator.forEachRemaining(fields::add);
            fields.sort(Comparator.comparing(Map.Entry::getKey));
            fields.forEach(entry -> result.set(entry.getKey(), canonical(entry.getValue())));
            return result;
        }
        if (source.isArray()) {
            ArrayNode result = MAPPER.createArrayNode();
            source.forEach(item -> result.add(canonical(item)));
            return result;
        }
        return source.deepCopy();
    }
}
