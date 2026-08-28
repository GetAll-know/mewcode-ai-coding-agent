package com.codepilot.memory.v2.maintenance;

import java.time.Instant;
import java.util.UUID;

/** Low-sensitivity health assessment; decay is derived and never rewrites memory content. */
public record LifecycleAssessment(UUID memoryId, Instant asOf, double baseHealth,
                                  double decayFactor, double health, boolean protectedMemory) {
    public LifecycleAssessment {
        if (memoryId == null || asOf == null) throw new IllegalArgumentException("assessment identity is required");
        unit(baseHealth, "baseHealth");
        unit(decayFactor, "decayFactor");
        unit(health, "health");
    }

    private static void unit(double value, String field) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(field + " must be between zero and one");
        }
    }
}
