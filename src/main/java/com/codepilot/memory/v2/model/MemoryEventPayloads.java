package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.MemoryRecord;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class MemoryEventPayloads {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private MemoryEventPayloads() {}

    public static ObjectNode created(MemoryRecord record) {
        ObjectNode payload = MAPPER.createObjectNode(); payload.set("record", MemoryRecordJson.write(record)); return payload;
    }
    public static ObjectNode revised(MemoryRecord record) { return created(record); }
    public static ObjectNode memory(UUID memoryId) {
        ObjectNode payload = MAPPER.createObjectNode(); payload.put("memoryId", Objects.requireNonNull(memoryId).toString()); return payload;
    }
    public static ObjectNode evidenceAttached(UUID memoryId, EvidenceRef evidence) {
        ObjectNode payload = memory(memoryId); payload.set("evidence", MemoryRecordJson.writeEvidence(evidence)); return payload;
    }
    public static ObjectNode evidenceRemoved(UUID memoryId, String evidenceId, String reason) {
        ObjectNode payload = memory(memoryId); payload.put("evidenceId", required(evidenceId, "evidenceId"));
        payload.put("reason", reason == null ? "" : reason); return payload;
    }
    public static ObjectNode usageObserved(UUID memoryId, String sessionEventId, Instant injectedAt) {
        ObjectNode payload = memory(memoryId); payload.put("sessionEventId", required(sessionEventId, "sessionEventId"));
        payload.put("injectedAt", Objects.requireNonNull(injectedAt, "injectedAt").toString()); return payload;
    }
    public static ObjectNode feedbackRecorded(UUID memoryId, String sessionId,
                                              String kind, String injectionEventId) {
        ObjectNode payload = memory(memoryId);
        payload.put("sessionId", sessionId == null ? "" : sessionId);
        payload.put("kind", required(kind, "kind"));
        payload.put("injectionEventId", required(injectionEventId, "injectionEventId"));
        return payload;
    }
    public static ObjectNode taskCooccurrenceObserved(UUID memoryId, String sessionId,
                                                       String terminalEventId) {
        ObjectNode payload = memory(memoryId);
        payload.put("sessionId", required(sessionId, "sessionId"));
        payload.put("terminalEventId", required(terminalEventId, "terminalEventId"));
        payload.put("attributed", false);
        return payload;
    }
    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required"); return value;
    }
}
