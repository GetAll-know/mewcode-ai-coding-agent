package com.codepilot.evolution.install;

import java.nio.file.Path;

public record SkillInstallationConfig(Path evolutionRoot, Path installedSkillsRoot) {
    public SkillInstallationConfig {
        if (evolutionRoot == null || installedSkillsRoot == null) throw new IllegalArgumentException("skill paths are required");
        evolutionRoot = evolutionRoot.toAbsolutePath().normalize();
        installedSkillsRoot = installedSkillsRoot.toAbsolutePath().normalize();
    }
}
