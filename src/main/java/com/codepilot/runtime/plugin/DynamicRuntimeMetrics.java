package com.codepilot.runtime.plugin;

/** Bounded, content-free counters for dynamic plugin runtime diagnostics. */
public record DynamicRuntimeMetrics(long reconciliationCount,
                                    long reconciliationActions,
                                    long lastReconciliationNanos,
                                    long maxReconciliationNanos,
                                    long activeLeases,
                                    long quiesceCount,
                                    long totalQuiesceNanos,
                                    long quiesceTimeouts,
                                    long automaticRetryAttempts,
                                    long automaticRetrySuccesses,
                                    long automaticRetryExhausted,
                                    long queuedManagementOperations,
                                    long queuedManagementFailures) {
    public DynamicRuntimeMetrics {
        if (reconciliationCount < 0 || reconciliationActions < 0
                || lastReconciliationNanos < 0 || maxReconciliationNanos < 0
                || activeLeases < 0 || quiesceCount < 0
                || totalQuiesceNanos < 0 || quiesceTimeouts < 0
                || automaticRetryAttempts < 0 || automaticRetrySuccesses < 0
                || automaticRetryExhausted < 0 || queuedManagementOperations < 0
                || queuedManagementFailures < 0) {
            throw new IllegalArgumentException("runtime metrics must be non-negative");
        }
    }

    public DynamicRuntimeMetrics(long reconciliationCount,
                                 long reconciliationActions,
                                 long lastReconciliationNanos,
                                 long maxReconciliationNanos,
                                 long activeLeases,
                                 long quiesceCount,
                                 long totalQuiesceNanos,
                                 long quiesceTimeouts) {
        this(reconciliationCount, reconciliationActions, lastReconciliationNanos,
                maxReconciliationNanos, activeLeases, quiesceCount,
                totalQuiesceNanos, quiesceTimeouts, 0, 0, 0, 0, 0);
    }

    public static DynamicRuntimeMetrics empty() {
        return new DynamicRuntimeMetrics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }
}
