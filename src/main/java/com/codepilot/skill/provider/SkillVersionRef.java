package com.codepilot.skill.provider;

public record SkillVersionRef(String value) {
    public SkillVersionRef {
        if (value == null || !value.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("skill version must be a SHA-256 hex digest");
    }
}
