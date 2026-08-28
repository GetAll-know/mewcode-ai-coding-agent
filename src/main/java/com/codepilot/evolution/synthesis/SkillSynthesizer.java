package com.codepilot.evolution.synthesis;

@FunctionalInterface
public interface SkillSynthesizer {
    SkillArtifact synthesize(SkillSynthesisContext context) throws Exception;
}
