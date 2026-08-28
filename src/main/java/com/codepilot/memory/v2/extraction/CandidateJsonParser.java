package com.codepilot.memory.v2.extraction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryType;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Strict parser with one bounded repair attempt for a fenced JSON response. */
public final class CandidateJsonParser {
    private static final Set<String> BATCH_FIELDS = Set.of(
            "schemaVersion", "sessionId", "extractorVersion", "candidates");
    private static final Set<String> CANDIDATE_FIELDS = Set.of(
            "temporaryId", "proposedScope", "proposedType", "title", "atomicClaim",
            "evidenceEventSeqs", "validUntil", "confidence", "procedureCandidate");

    private final ObjectMapper mapper;
    private final int maxInputCharacters;

    public CandidateJsonParser() {
        this(256_000);
    }

    public CandidateJsonParser(int maxInputCharacters) {
        if (maxInputCharacters < 1_024) throw new IllegalArgumentException("maxInputCharacters is too small");
        this.mapper = new ObjectMapper();
        this.maxInputCharacters = maxInputCharacters;
    }

    public CandidateBatch parse(String input) throws CandidateValidationException {
        if (input == null || input.isBlank()) throw error("json-empty", "candidate JSON is empty");
        if (input.length() > maxInputCharacters) throw error("json-too-large", "candidate JSON exceeds the input limit");
        JsonNode root;
        try {
            root = mapper.readTree(input);
        } catch (JsonProcessingException firstFailure) {
            String repaired = removeSingleJsonFence(input);
            if (repaired == null) throw new CandidateValidationException("json-invalid", "candidate JSON is invalid", firstFailure);
            try {
                root = mapper.readTree(repaired);
            } catch (JsonProcessingException secondFailure) {
                throw new CandidateValidationException("json-invalid", "candidate JSON remains invalid after one bounded repair", secondFailure);
            }
        }
        return parseRoot(root);
    }

    private CandidateBatch parseRoot(JsonNode root) throws CandidateValidationException {
        requireObject(root, "batch");
        requireExactFields(root, BATCH_FIELDS, "batch");
        String schemaVersion = requiredText(root, "schemaVersion");
        String sessionId = requiredText(root, "sessionId");
        String extractorVersion = requiredText(root, "extractorVersion");
        JsonNode candidatesNode = root.get("candidates");
        if (candidatesNode == null || !candidatesNode.isArray()) throw error("schema-type", "candidates must be an array");
        List<MemoryCandidate> candidates = new ArrayList<>();
        for (JsonNode node : candidatesNode) candidates.add(parseCandidate(node));
        return new CandidateBatch(schemaVersion, sessionId, extractorVersion, candidates);
    }

    private MemoryCandidate parseCandidate(JsonNode node) throws CandidateValidationException {
        requireObject(node, "candidate");
        requireExactFields(node, CANDIDATE_FIELDS, "candidate");
        try {
            MemoryScope scope = MemoryScope.valueOf(requiredText(node, "proposedScope"));
            MemoryType type = MemoryType.valueOf(requiredText(node, "proposedType"));
            JsonNode seqsNode = node.get("evidenceEventSeqs");
            if (seqsNode == null || !seqsNode.isArray()) throw error("schema-type", "evidenceEventSeqs must be an array");
            List<Long> seqs = new ArrayList<>();
            for (JsonNode seq : seqsNode) {
                if (!seq.canConvertToLong() || !seq.isIntegralNumber()) throw error("schema-type", "evidence sequence must be an integer");
                seqs.add(seq.longValue());
            }
            JsonNode validUntilNode = node.get("validUntil");
            Instant validUntil = validUntilNode == null || validUntilNode.isNull()
                    ? null : Instant.parse(requiredText(node, "validUntil"));
            JsonNode confidenceNode = node.get("confidence");
            if (confidenceNode == null || !confidenceNode.isNumber()) throw error("schema-type", "confidence must be numeric");
            JsonNode procedureNode = node.get("procedureCandidate");
            if (procedureNode == null || !procedureNode.isBoolean()) throw error("schema-type", "procedureCandidate must be boolean");
            return new MemoryCandidate(
                    requiredText(node, "temporaryId"), scope, type, requiredText(node, "title"),
                    requiredText(node, "atomicClaim"), seqs, validUntil,
                    confidenceNode.doubleValue(), procedureNode.booleanValue());
        } catch (IllegalArgumentException | DateTimeException failure) {
            throw new CandidateValidationException("schema-value", "candidate contains an invalid enum, time, or value", failure);
        }
    }

    private static void requireObject(JsonNode node, String name) throws CandidateValidationException {
        if (node == null || !node.isObject()) throw error("schema-type", name + " must be an object");
    }

    private static void requireExactFields(JsonNode node, Set<String> allowed, String name)
            throws CandidateValidationException {
        Set<String> actual = new HashSet<>();
        Iterator<String> names = node.fieldNames();
        names.forEachRemaining(actual::add);
        Set<String> unknown = new HashSet<>(actual);
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) throw error("schema-unknown-field", name + " contains unknown fields: " + unknown);
        Set<String> missing = new HashSet<>(allowed);
        missing.removeAll(actual);
        if (!missing.isEmpty()) throw error("schema-missing-field", name + " is missing fields: " + missing);
    }

    private static String requiredText(JsonNode node, String field) throws CandidateValidationException {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw error("schema-type", field + " must be non-blank text");
        }
        return value.textValue();
    }

    private static String removeSingleJsonFence(String input) {
        String trimmed = input.strip();
        if (!trimmed.startsWith("```json") || !trimmed.endsWith("```")) return null;
        String inner = trimmed.substring(7, trimmed.length() - 3).strip();
        return inner.isEmpty() ? null : inner;
    }

    private static CandidateValidationException error(String code, String message) {
        return new CandidateValidationException(code, message);
    }
}
