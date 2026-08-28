package com.codepilot.evolution.version;

import com.codepilot.evolution.synthesis.SkillArtifact;

import java.nio.file.Path;

public record SkillVersion(String id, String skillName, Path directory, SkillArtifact artifact) { }
