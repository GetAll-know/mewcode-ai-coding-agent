package com.codepilot.evolution.atom;

public record SkillUsageRef(String name, String version, String mode) {
    public SkillUsageRef {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("skill name is required");
        version = version == null ? "" : version;
        mode = mode == null ? "" : mode;
    }
}
