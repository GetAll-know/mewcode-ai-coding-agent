package com.codepilot.memory.v2.api;

import java.util.List;

public record EvidenceRef(String evidenceId, String sessionId, List<Long> eventSequences,
                          String sourceAuthority, String policyVersion, String modelId,
                          String contentHash, EvidenceStatus status) {
    public EvidenceRef {
        evidenceId = required(evidenceId, "evidenceId");
        sessionId = required(sessionId, "sessionId");
        eventSequences = eventSequences == null ? List.of() : List.copyOf(eventSequences);
        if (eventSequences.isEmpty() || eventSequences.stream().anyMatch(value -> value == null || value < 0)) {
            throw new IllegalArgumentException("eventSequences must contain non-negative values");
        }
        sourceAuthority = required(sourceAuthority, "sourceAuthority");
        policyVersion = required(policyVersion, "policyVersion");
        modelId = modelId == null ? "" : modelId;
        contentHash = required(contentHash, "contentHash");
        status = status == null ? EvidenceStatus.ACTIVE : status;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
