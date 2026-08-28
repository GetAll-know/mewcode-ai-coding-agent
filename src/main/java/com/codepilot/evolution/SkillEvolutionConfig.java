package com.codepilot.evolution;

import java.time.Duration;

public record SkillEvolutionConfig(
        boolean enabled,
        boolean autoGenerate,
        boolean autoCanary,
        boolean allowLossySessions,
        int maxRetries,
        int newSkillScoreThreshold,
        int candidatePromotionThreshold,
        double canaryProbability,
        int workerCount,
        Duration retryBackoff,
        int retentionDays,
        int canaryMinSamplesPerLane,
        Duration canaryObservationWindow,
        boolean userOptOut,
        boolean projectOptOut,
        int maxTrajectoryEvents,
        int rawTrajectoryRetentionDays,
        int sanitizedTrajectoryRetentionDays,
        int candidateRetentionDays,
        int auditRetentionDays
) {
    public SkillEvolutionConfig(boolean enabled, boolean autoGenerate, boolean autoCanary,
                                boolean allowLossySessions, int maxRetries,
                                int newSkillScoreThreshold, int candidatePromotionThreshold,
                                double canaryProbability) {
        this(enabled, autoGenerate, autoCanary, allowLossySessions, maxRetries,
                newSkillScoreThreshold, candidatePromotionThreshold, canaryProbability,
                1, Duration.ofSeconds(30), 30, 10, Duration.ofDays(7), false, false, 10_000,
                30, 14, 90, 365);
    }

    public SkillEvolutionConfig(boolean enabled, boolean autoGenerate, boolean autoCanary,
                                boolean allowLossySessions, int maxRetries,
                                int newSkillScoreThreshold, int candidatePromotionThreshold,
                                double canaryProbability, int workerCount,
                                Duration retryBackoff, int retentionDays) {
        this(enabled, autoGenerate, autoCanary, allowLossySessions, maxRetries,
                newSkillScoreThreshold, candidatePromotionThreshold, canaryProbability,
                workerCount, retryBackoff, retentionDays, 10, Duration.ofDays(7), false, false, 10_000,
                retentionDays, 14, 90, 365);
    }

    public SkillEvolutionConfig(boolean enabled, boolean autoGenerate, boolean autoCanary,
                                boolean allowLossySessions, int maxRetries,
                                int newSkillScoreThreshold, int candidatePromotionThreshold,
                                double canaryProbability, int workerCount, Duration retryBackoff,
                                int retentionDays, int canaryMinSamplesPerLane,
                                Duration canaryObservationWindow) {
        this(enabled, autoGenerate, autoCanary, allowLossySessions, maxRetries,
                newSkillScoreThreshold, candidatePromotionThreshold, canaryProbability,
                workerCount, retryBackoff, retentionDays, canaryMinSamplesPerLane,
                canaryObservationWindow, false, false, 10_000, retentionDays, 14, 90, 365);
    }

    public SkillEvolutionConfig(boolean enabled, boolean autoGenerate, boolean autoCanary,
                                boolean allowLossySessions, int maxRetries,
                                int newSkillScoreThreshold, int candidatePromotionThreshold,
                                double canaryProbability, int workerCount, Duration retryBackoff,
                                int retentionDays, int canaryMinSamplesPerLane,
                                Duration canaryObservationWindow, boolean userOptOut,
                                boolean projectOptOut) {
        this(enabled, autoGenerate, autoCanary, allowLossySessions, maxRetries,
                newSkillScoreThreshold, candidatePromotionThreshold, canaryProbability,
                workerCount, retryBackoff, retentionDays, canaryMinSamplesPerLane,
                canaryObservationWindow, userOptOut, projectOptOut, 10_000,
                retentionDays, 14, 90, 365);
    }

    public SkillEvolutionConfig(boolean enabled, boolean autoGenerate, boolean autoCanary,
                                boolean allowLossySessions, int maxRetries,
                                int newSkillScoreThreshold, int candidatePromotionThreshold,
                                double canaryProbability, int workerCount, Duration retryBackoff,
                                int retentionDays, int canaryMinSamplesPerLane,
                                Duration canaryObservationWindow, boolean userOptOut,
                                boolean projectOptOut, int maxTrajectoryEvents) {
        this(enabled, autoGenerate, autoCanary, allowLossySessions, maxRetries,
                newSkillScoreThreshold, candidatePromotionThreshold, canaryProbability,
                workerCount, retryBackoff, retentionDays, canaryMinSamplesPerLane,
                canaryObservationWindow, userOptOut, projectOptOut, maxTrajectoryEvents,
                retentionDays, 14, 90, 365);
    }

    public SkillEvolutionConfig {
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be non-negative");
        if (newSkillScoreThreshold < 0) throw new IllegalArgumentException("newSkillScoreThreshold must be non-negative");
        if (candidatePromotionThreshold < newSkillScoreThreshold)
            throw new IllegalArgumentException("candidatePromotionThreshold must be >= newSkillScoreThreshold");
        if (canaryProbability < 0 || canaryProbability > 1)
            throw new IllegalArgumentException("canaryProbability must be in [0,1]");
        if (workerCount < 1) throw new IllegalArgumentException("workerCount must be positive");
        if (retryBackoff == null || retryBackoff.isNegative() || retryBackoff.isZero())
            throw new IllegalArgumentException("retryBackoff must be positive");
        if (retentionDays < 1) throw new IllegalArgumentException("retentionDays must be positive");
        if (canaryMinSamplesPerLane < 1)
            throw new IllegalArgumentException("canaryMinSamplesPerLane must be positive");
        if (canaryObservationWindow == null || canaryObservationWindow.isZero()
                || canaryObservationWindow.isNegative())
            throw new IllegalArgumentException("canaryObservationWindow must be positive");
        if (maxTrajectoryEvents < 1)
            throw new IllegalArgumentException("maxTrajectoryEvents must be positive");
        if (rawTrajectoryRetentionDays < 1 || sanitizedTrajectoryRetentionDays < 1
                || candidateRetentionDays < 1 || auditRetentionDays < 1)
            throw new IllegalArgumentException("all retention periods must be positive");
        if (!enabled && (autoGenerate || autoCanary))
            throw new IllegalArgumentException("automatic evolution requires enabled=true");
        if (autoCanary && !autoGenerate)
            throw new IllegalArgumentException("autoCanary requires autoGenerate=true");
    }

    public static SkillEvolutionConfig defaults() {
        return new SkillEvolutionConfig(false, false, false, false, 3, 7, 10, 0.2,
                1, Duration.ofSeconds(30), 30, 10, Duration.ofDays(7), false, false, 10_000,
                30, 14, 90, 365);
    }

    public boolean optedOut() { return userOptOut || projectOptOut; }
}
