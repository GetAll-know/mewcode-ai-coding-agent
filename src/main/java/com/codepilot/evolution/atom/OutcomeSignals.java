package com.codepilot.evolution.atom;

/** Objective, version-attributable signals used by canary evaluation. */
public record OutcomeSignals(boolean completed, int toolErrors, int toolTimeouts, int retries,
                             int duplicateToolCalls, boolean cancelled, long inputTokens,
                             long outputTokens, long durationMillis, boolean validationPassed,
                             boolean validationFailed, boolean userRejected, boolean safetyFailure) {
    public OutcomeSignals {
        if (toolErrors < 0 || toolTimeouts < 0 || retries < 0 || duplicateToolCalls < 0
                || inputTokens < 0 || outputTokens < 0 || durationMillis < 0)
            throw new IllegalArgumentException("signal counts must be non-negative");
    }

    public OutcomeSignals(boolean completed, int toolErrors, int retries, boolean cancelled) {
        this(completed, toolErrors, 0, retries, 0, cancelled, 0, 0, 0,
                false, false, false, false);
    }

    public static OutcomeSignals success() {
        return new OutcomeSignals(true, 0, 0, 0, 0, false, 0, 0, 0,
                false, false, false, false);
    }
}
