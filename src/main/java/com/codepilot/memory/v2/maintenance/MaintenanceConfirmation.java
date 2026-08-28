package com.codepilot.memory.v2.maintenance;

/** Confirmation is deliberately bound to one immutable dry-run plan. */
public record MaintenanceConfirmation(String planId, String operator, String reason, boolean confirmed) {
    public MaintenanceConfirmation {
        planId = required(planId, "planId");
        operator = required(operator, "operator");
        reason = required(reason, "reason");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
