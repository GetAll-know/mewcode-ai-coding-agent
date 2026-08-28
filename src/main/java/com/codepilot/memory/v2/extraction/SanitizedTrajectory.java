package com.codepilot.memory.v2.extraction;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/** Host-sanitized input. Authorities are derived from session envelopes, never model output. */
public record SanitizedTrajectory(
        String sessionId,
        JsonNode content,
        Map<Long, EvidenceAuthority> evidenceAuthorities,
        String redactionRuleVersion) {
    public SanitizedTrajectory {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("sessionId is required");
        if (content == null) throw new IllegalArgumentException("content is required");
        evidenceAuthorities = evidenceAuthorities == null ? Map.of() : Map.copyOf(evidenceAuthorities);
        if (redactionRuleVersion == null || redactionRuleVersion.isBlank()) {
            throw new IllegalArgumentException("redactionRuleVersion is required");
        }
    }
}
