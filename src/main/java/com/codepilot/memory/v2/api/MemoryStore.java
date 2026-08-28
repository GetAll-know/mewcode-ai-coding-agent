package com.codepilot.memory.v2.api;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

public interface MemoryStore extends AutoCloseable {
    AppendResult append(MemoryEvent event) throws Exception;
    MemoryPage current(MemoryFilter filter) throws Exception;
    List<MemoryEvent> history(java.util.UUID memoryId) throws Exception;
    List<MemoryRecord> allCurrent() throws Exception;
    @Override void close() throws Exception;

    record MemoryEvent(int formatVersion, String eventId, String scopeKey, long sequence,
                       Instant time, String idempotencyKey, String eventType, boolean ignorable,
                       JsonNode payload, String previousHash, String eventHash) {
        public MemoryEvent {
            if (formatVersion <= 0 || sequence <= 0) throw new IllegalArgumentException("invalid event version or sequence");
            eventId = required(eventId, "eventId");
            scopeKey = required(scopeKey, "scopeKey");
            if (time == null) throw new IllegalArgumentException("time is required");
            idempotencyKey = required(idempotencyKey, "idempotencyKey");
            eventType = required(eventType, "eventType");
            if (payload == null) throw new IllegalArgumentException("payload is required");
            previousHash = previousHash == null ? "" : previousHash;
            eventHash = required(eventHash, "eventHash");
        }
        private static String required(String value, String field) {
            if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
            return value;
        }
    }
}
