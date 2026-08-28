package com.mewcode.evolution.synthesis;

@FunctionalInterface
public interface SkillSynthesizer {
    SkillArtifact synthesize(SkillSynthesisContext context) throws Exception;
}
