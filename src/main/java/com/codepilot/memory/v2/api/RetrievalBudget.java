package com.codepilot.memory.v2.api;

import java.time.Duration;

public record RetrievalBudget(int totalTokens, int fixedTokens, int perItemTokens,
                              int maxItems, Duration deadline) {
    public RetrievalBudget {
        if (totalTokens <= 0 || perItemTokens <= 0 || maxItems <= 0) {
            throw new IllegalArgumentException("retrieval token and item limits must be positive");
        }
        if (fixedTokens < 0 || fixedTokens > totalTokens) {
            throw new IllegalArgumentException("fixedTokens must be within the total budget");
        }
        if (deadline == null || deadline.isZero() || deadline.isNegative()) {
            throw new IllegalArgumentException("deadline must be positive");
        }
    }

    public int recalledTokens() { return totalTokens - fixedTokens; }
}
