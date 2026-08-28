package com.codepilot.evolution.candidate;

import java.util.List;

public record CandidateRoutingDecision(
        String atomId,
        List<String> consideredCandidateIds,
        String selectedCandidateId,
        int score,
        String reason
) {
    public CandidateRoutingDecision {
        consideredCandidateIds = consideredCandidateIds == null ? List.of() : List.copyOf(consideredCandidateIds);
        selectedCandidateId = selectedCandidateId == null ? "" : selectedCandidateId;
        reason = reason == null ? "" : reason;
    }
}
