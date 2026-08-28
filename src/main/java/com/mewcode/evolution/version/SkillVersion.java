package com.mewcode.evolution.version;

import com.mewcode.evolution.synthesis.SkillArtifact;

import java.nio.file.Path;

public record SkillVersion(String id, String skillName, Path directory, SkillArtifact artifact) { }
