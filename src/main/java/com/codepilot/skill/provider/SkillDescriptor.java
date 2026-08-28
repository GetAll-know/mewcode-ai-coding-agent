package com.codepilot.skill.provider;

import java.util.List;

public record SkillDescriptor(
        String name,
        String description,
        String mode,
        List<String> allowedTools,
        String source,
        SkillVersionRef version
) {
    public SkillDescriptor { allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools); }
}
