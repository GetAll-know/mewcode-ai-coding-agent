package com.codepilot.evolution.version;

public record SkillDecision(long time, String action, String skillName, String versionId,
                            String actor, String reason, java.util.Map<String, Object> metadata) {
    public SkillDecision {
        metadata = metadata == null ? java.util.Map.of() : java.util.Map.copyOf(metadata);
    }
    public SkillDecision(long time, String action, String skillName, String versionId,
                         String actor, String reason) {
        this(time, action, skillName, versionId, actor, reason, java.util.Map.of());
    }
}
