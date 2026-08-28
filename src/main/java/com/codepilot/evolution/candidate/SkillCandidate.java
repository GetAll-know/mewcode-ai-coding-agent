package com.codepilot.evolution.candidate;

import java.util.List;

public record SkillCandidate(
        String id,
        String name,
        String description,
        CandidateStatus status,
        int cumulativeScore,
        List<SkillContribution> contributions
) {
    public SkillCandidate {
        if (id == null || id.isBlank() || name == null || name.isBlank())
            throw new IllegalArgumentException("candidate id and name are required");
        description = description == null ? "" : description;
        if (status == null) status = CandidateStatus.BABY;
        contributions = contributions == null ? List.of() : List.copyOf(contributions);
    }
}
