package com.codepilot.evolution.canary;

public record EvaluationWeights(double completion, double validation,
                                double toolError, double timeout, double cancellation,
                                double retry, double duplicate, double userReject,
                                double tokenPerThousand, double durationPerSecond,
                                double judge) {
    public static EvaluationWeights defaults() {
        return new EvaluationWeights(5, 3, -2, -2, -3, -0.5, -0.5, -3, -0.02, -0.01, 0.5);
    }
}
