package com.codepilot.evolution.version;

import java.util.Map;

public record SkillEvaluationRecord(long time, String skillName, String versionId,
                                    Map<String, Object> signals, double score) {
    public SkillEvaluationRecord { signals = signals == null ? Map.of() : Map.copyOf(signals); }
}
