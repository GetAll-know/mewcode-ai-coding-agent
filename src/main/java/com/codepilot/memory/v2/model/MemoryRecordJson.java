package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Explicit codec keeps the on-disk representation independent from Jackson modules. */
public final class MemoryRecordJson {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MemoryRecordJson() {}

    public static ObjectNode write(MemoryRecord record) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", record.id().toString()); node.put("revision", record.revision());
        node.put("scope", record.scope().name()); node.put("scopeKey", record.scopeKey());
        node.put("type", record.type().name()); node.put("status", record.status().name());
        node.put("title", record.title()); node.put("content", record.content());
        node.put("normalizedKey", record.normalizedKey()); node.put("importance", record.importance());
        node.put("confidence", record.confidence()); putInstant(node, "validFrom", record.validFrom());
        putInstant(node, "validUntil", record.validUntil()); putInstant(node, "createdAt", record.createdAt());
        putInstant(node, "updatedAt", record.updatedAt()); putInstant(node, "lastInjectedAt", record.lastInjectedAt());
        node.put("injectionCount", record.injectionCount()); node.put("sensitivity", record.sensitivity().name());
        node.put("contentHash", record.contentHash());
        ArrayNode evidence = node.putArray("evidenceSet");
        record.evidenceSet().forEach(item -> evidence.add(writeEvidence(item)));
        ArrayNode relations = node.putArray("relations");
        record.relations().forEach(item -> {
            ObjectNode relation = relations.addObject();
            relation.put("type", item.type().name()); relation.put("targetId", item.targetId().toString());
        });
        ObjectNode metadata = node.putObject("metadata");
        record.metadata().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> metadata.put(entry.getKey(), entry.getValue()));
        return node;
    }

    public static MemoryRecord read(JsonNode node) {
        ArrayList<EvidenceRef> evidence = new ArrayList<>();
        node.path("evidenceSet").forEach(item -> evidence.add(readEvidence(item)));
        ArrayList<MemoryRelation> relations = new ArrayList<>();
        node.path("relations").forEach(item -> relations.add(new MemoryRelation(
                RelationType.valueOf(text(item, "type")), UUID.fromString(text(item, "targetId")))));
        LinkedHashMap<String, String> metadata = new LinkedHashMap<>();
        node.path("metadata").fields().forEachRemaining(entry -> metadata.put(entry.getKey(), entry.getValue().asText()));
        return new MemoryRecord(UUID.fromString(text(node, "id")), node.path("revision").asLong(),
                MemoryScope.valueOf(text(node, "scope")), text(node, "scopeKey"),
                MemoryType.valueOf(text(node, "type")), MemoryStatus.valueOf(text(node, "status")),
                text(node, "title"), text(node, "content"), text(node, "normalizedKey"),
                node.path("importance").asDouble(), node.path("confidence").asDouble(),
                instant(node, "validFrom"), instant(node, "validUntil"), instant(node, "createdAt"),
                instant(node, "updatedAt"), instant(node, "lastInjectedAt"), node.path("injectionCount").asLong(),
                evidence, relations, Sensitivity.valueOf(text(node, "sensitivity")), text(node, "contentHash"), metadata);
    }

    public static ObjectNode writeEvidence(EvidenceRef item) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("evidenceId", item.evidenceId()); node.put("sessionId", item.sessionId());
        ArrayNode sequences = node.putArray("eventSequences"); item.eventSequences().forEach(sequences::add);
        node.put("sourceAuthority", item.sourceAuthority()); node.put("policyVersion", item.policyVersion());
        node.put("modelId", item.modelId()); node.put("contentHash", item.contentHash());
        node.put("status", item.status().name()); return node;
    }

    public static EvidenceRef readEvidence(JsonNode node) {
        ArrayList<Long> sequences = new ArrayList<>(); node.path("eventSequences").forEach(v -> sequences.add(v.asLong()));
        return new EvidenceRef(text(node, "evidenceId"), text(node, "sessionId"), sequences,
                text(node, "sourceAuthority"), text(node, "policyVersion"), node.path("modelId").asText(""),
                text(node, "contentHash"), EvidenceStatus.valueOf(text(node, "status")));
    }

    private static void putInstant(ObjectNode node, String field, Instant value) {
        if (value == null) node.putNull(field); else node.put(field, value.toString());
    }
    private static Instant instant(JsonNode node, String field) {
        JsonNode value = node.get(field); return value == null || value.isNull() ? null : Instant.parse(value.asText());
    }
    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) throw new IllegalArgumentException(field + " is required");
        return value.asText();
    }
}
