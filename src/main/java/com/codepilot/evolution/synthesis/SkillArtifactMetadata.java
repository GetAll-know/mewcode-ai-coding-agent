package com.codepilot.evolution.synthesis;

import java.util.Map;

/** Deterministic provenance and validation metadata committed with an immutable Skill version. */
public record SkillArtifactMetadata(String sourceHash, String synthesizer,
                                    String promptVersion, String ruleVersion,
                                    String configFingerprint, Map<String, Object> validation,
                                    long evidenceTimeMillis) {
    public SkillArtifactMetadata {
        sourceHash = safe(sourceHash);
        synthesizer = safe(synthesizer);
        promptVersion = safe(promptVersion);
        ruleVersion = safe(ruleVersion);
        configFingerprint = safe(configFingerprint);
        validation = validation == null ? Map.of() : Map.copyOf(validation);
        if (evidenceTimeMillis < 0) throw new IllegalArgumentException("evidenceTimeMillis cannot be negative");
    }
    public static SkillArtifactMetadata empty() {
        return new SkillArtifactMetadata("", "", "", "", "", Map.of(), 0);
    }
    private static String safe(String value) { return value == null ? "" : value; }
}
