package com.codepilot.evolution.job;

public record EvolutionJobSnapshot(String id, int maxRetries, EvolutionJobStatus status,
                                   int attempts, String error, long updatedAtMillis) {
    public EvolutionJobSnapshot {
        error = error == null ? "" : error;
    }
}
