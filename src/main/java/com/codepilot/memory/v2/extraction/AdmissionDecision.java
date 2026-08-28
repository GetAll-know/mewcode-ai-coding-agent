package com.codepilot.memory.v2.extraction;

public record AdmissionDecision(AdmissionAction action, String reasonCode) {
    public AdmissionDecision {
        if (action == null) throw new IllegalArgumentException("action is required");
        if (reasonCode == null || reasonCode.isBlank()) throw new IllegalArgumentException("reasonCode is required");
    }
}
