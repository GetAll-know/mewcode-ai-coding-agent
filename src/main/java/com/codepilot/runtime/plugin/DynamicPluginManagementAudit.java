package com.codepilot.runtime.plugin;

/** Content-free management audit record safe for host diagnostics. */
public record DynamicPluginManagementAudit(long time, String requestId, String callerId,
                                           DynamicPluginManagementOperation operation,
                                           String pluginId, Outcome outcome,
                                           String failureType, long reconciliationVersion) {
    public DynamicPluginManagementAudit {
        if (time < 0 || reconciliationVersion < 0) {
            throw new IllegalArgumentException("audit time and version must be non-negative");
        }
        java.util.Objects.requireNonNull(requestId, "request id");
        java.util.Objects.requireNonNull(callerId, "caller id");
        java.util.Objects.requireNonNull(operation, "operation");
        pluginId = pluginId == null ? "" : pluginId;
        java.util.Objects.requireNonNull(outcome, "outcome");
        failureType = failureType == null ? "" : failureType;
    }

    public enum Outcome {
        SUCCEEDED,
        FAILED,
        DENIED
    }
}
