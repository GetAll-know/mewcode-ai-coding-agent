package com.codepilot.evolution.canary;

@FunctionalInterface
public interface LlmOutcomeJudge {
    /** Returns a bounded quality adjustment in [-1, 1]. */
    double judge(String sanitizedEvidence) throws Exception;
}
