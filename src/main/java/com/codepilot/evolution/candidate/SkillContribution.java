package com.codepilot.evolution.candidate;

public record SkillContribution(String atomId, String intent, int score, String reason) {
    public SkillContribution {
        if (atomId == null || atomId.isBlank()) throw new IllegalArgumentException("atom id is required");
        if (score < 0 || score > 10) throw new IllegalArgumentException("contribution score must be in [0,10]");
        intent = intent == null ? "" : intent;
        reason = reason == null ? "" : reason;
    }
}
