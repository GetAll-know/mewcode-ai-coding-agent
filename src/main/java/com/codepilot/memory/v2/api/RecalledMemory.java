package com.codepilot.memory.v2.api;

public record RecalledMemory(MemoryRecord record, double score, String route,
                             int estimatedTokens, String policyVersion) {
    public RecalledMemory {
        if (record == null) throw new IllegalArgumentException("record is required");
        if (!Double.isFinite(score) || score < 0 || score > 1) {
            throw new IllegalArgumentException("score must be between 0 and 1");
        }
        route = route == null ? "" : route;
        if (estimatedTokens < 0) throw new IllegalArgumentException("estimatedTokens must be non-negative");
        policyVersion = policyVersion == null ? "" : policyVersion;
    }
}
