package com.codepilot.runtime.spi;

import java.util.Map;

/** Immutable, low-sensitivity view returned by a {@link HealthCheck}. */
public record HealthSnapshot(String componentId, Status status, String failureType,
                             Map<String, Long> metrics) {
    public HealthSnapshot {
        if (componentId == null || componentId.isBlank()) {
            throw new IllegalArgumentException("health component id is required");
        }
        status = status == null ? Status.UNKNOWN : status;
        failureType = failureType == null ? "" : failureType;
        if (!failureType.isEmpty() && !failureType.matches("[A-Za-z0-9_.$-]+")) {
            throw new IllegalArgumentException("health failure type must not contain details");
        }
        metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        if (metrics.keySet().stream().anyMatch(key -> key == null || !key.matches("[a-z][a-zA-Z0-9]*"))) {
            throw new IllegalArgumentException("health metric names must be stable identifiers");
        }
    }

    public enum Status {
        UP,
        DEGRADED,
        DOWN,
        DISABLED,
        UNKNOWN
    }
}
