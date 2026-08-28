package com.codepilot.evolution.canary;

import java.time.Duration;

public record CanaryConfig(boolean enabled, boolean paused, double probability,
                           int minSamplesPerLane, Duration maxAge,
                           EvaluationWeights weights, boolean llmJudgeEnabled) {
    public CanaryConfig {
        if (probability < 0 || probability > 1) throw new IllegalArgumentException("probability must be in [0,1]");
        if (minSamplesPerLane < 1) throw new IllegalArgumentException("minSamplesPerLane must be positive");
        if (maxAge == null || maxAge.isZero() || maxAge.isNegative()) throw new IllegalArgumentException("maxAge must be positive");
        weights = weights == null ? EvaluationWeights.defaults() : weights;
    }
    public static CanaryConfig defaults() {
        return new CanaryConfig(false, false, 0.2, 10, Duration.ofDays(7), EvaluationWeights.defaults(), false);
    }
}
