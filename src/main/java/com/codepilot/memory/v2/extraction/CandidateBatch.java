package com.codepilot.memory.v2.extraction;

import java.util.List;

/** Versioned extractor result. The extractor never receives write authority. */
public record CandidateBatch(
        String schemaVersion,
        String sessionId,
        String extractorVersion,
        List<MemoryCandidate> candidates) {
    public static final String CURRENT_SCHEMA_VERSION = "memory-candidate-v1";

    public CandidateBatch {
        schemaVersion = required(schemaVersion, "schemaVersion");
        sessionId = required(sessionId, "sessionId");
        extractorVersion = required(extractorVersion, "extractorVersion");
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
