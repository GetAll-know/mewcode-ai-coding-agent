package com.codepilot.memory.v2;

import java.time.Duration;

/** Validated Memory V2 runtime settings. */
public record MemoryConfig(
        boolean enabled,
        boolean autoCapture,
        boolean autoActivateProjectDecisions,
        boolean requireConfirmationForUserMemory,
        RetrievalMode retrievalMode,
        int maxInjectedTokens,
        int maxInjectedItems,
        int fixedContextTokens,
        Duration recallDeadline,
        int workerCount,
        int maxRetries,
        Duration retryBackoff,
        int episodeRetentionDays,
        int checkpointRetentionDays,
        int auditRetentionDays,
        boolean modelRerankEnabled,
        boolean encryptedSensitiveMemoryEnabled,
        boolean worktreeMemoryIsolation) {

    public MemoryConfig {
        retrievalMode = retrievalMode == null ? RetrievalMode.LEXICAL : retrievalMode;
        recallDeadline = requirePositive(recallDeadline, "recallDeadline");
        retryBackoff = requirePositive(retryBackoff, "retryBackoff");
        positive(maxInjectedTokens, "maxInjectedTokens");
        positive(maxInjectedItems, "maxInjectedItems");
        nonNegative(fixedContextTokens, "fixedContextTokens");
        positive(workerCount, "workerCount");
        nonNegative(maxRetries, "maxRetries");
        positive(episodeRetentionDays, "episodeRetentionDays");
        positive(checkpointRetentionDays, "checkpointRetentionDays");
        positive(auditRetentionDays, "auditRetentionDays");
        if (fixedContextTokens > maxInjectedTokens) {
            throw new IllegalArgumentException("fixedContextTokens cannot exceed maxInjectedTokens");
        }
        if (modelRerankEnabled && retrievalMode == RetrievalMode.LEXICAL) {
            throw new IllegalArgumentException("model reranking requires HYBRID retrieval mode");
        }
    }

    public static MemoryConfig defaults() {
        return new MemoryConfig(true, false, false, true, RetrievalMode.LEXICAL,
                3_000, 8, 800, Duration.ofMillis(500), 1, 3,
                Duration.ofSeconds(30), 30, 7, 365, false, false, false);
    }

    public int recalledContextTokens() {
        return maxInjectedTokens - fixedContextTokens;
    }

    public enum RetrievalMode { LEXICAL, HYBRID }

    private static Duration requirePositive(Duration value, String field) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    private static void positive(int value, String field) {
        if (value <= 0) throw new IllegalArgumentException(field + " must be positive");
    }

    private static void nonNegative(int value, String field) {
        if (value < 0) throw new IllegalArgumentException(field + " must be non-negative");
    }
}
