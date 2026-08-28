package com.codepilot.memory.v2.retrieval;

@FunctionalInterface
public interface TokenEstimator {
    int estimate(String text);

    default String version() {
        return "custom";
    }
}
