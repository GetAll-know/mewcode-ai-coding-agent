package com.codepilot.evolution.atom;

import java.util.List;

public record TrajectoryAtom(
        String id,
        String sessionId,
        long startSeq,
        long endSeqExclusive,
        String intent,
        String summary,
        List<String> tags,
        List<SkillUsageRef> usedSkills,
        OutcomeSignals outcome,
        List<Long> sourceEventSeqs
) {
    public TrajectoryAtom {
        if (id == null || id.isBlank() || sessionId == null || sessionId.isBlank())
            throw new IllegalArgumentException("atom id and session id are required");
        if (startSeq < 0 || endSeqExclusive <= startSeq)
            throw new IllegalArgumentException("invalid half-open atom seq range");
        intent = intent == null ? "" : intent;
        summary = summary == null ? "" : summary;
        tags = tags == null ? List.of() : List.copyOf(tags);
        usedSkills = usedSkills == null ? List.of() : List.copyOf(usedSkills);
        outcome = outcome == null ? OutcomeSignals.success() : outcome;
        sourceEventSeqs = sourceEventSeqs == null ? List.of() : List.copyOf(sourceEventSeqs);
        if (sourceEventSeqs.stream().anyMatch(seq -> seq < startSeq || seq >= endSeqExclusive))
            throw new IllegalArgumentException("atom source event falls outside seq range");
    }
}
