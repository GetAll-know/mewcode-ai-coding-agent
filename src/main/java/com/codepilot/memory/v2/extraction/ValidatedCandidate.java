package com.codepilot.memory.v2.extraction;

import java.util.Map;

public record ValidatedCandidate(
        String sessionId,
        MemoryCandidate candidate,
        Map<Long, EvidenceAuthority> evidenceAuthorities,
        boolean hasUserEvidence) {
    public ValidatedCandidate {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("sessionId is required");
        if (candidate == null) throw new IllegalArgumentException("candidate is required");
        evidenceAuthorities = evidenceAuthorities == null ? Map.of() : Map.copyOf(evidenceAuthorities);
    }

    public ValidatedCandidate(MemoryCandidate candidate,
                              Map<Long, EvidenceAuthority> evidenceAuthorities,
                              boolean hasUserEvidence) {
        this("unknown-session", candidate, evidenceAuthorities, hasUserEvidence);
    }
}
