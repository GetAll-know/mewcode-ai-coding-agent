package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.Sensitivity;

/** Host-derived facts. None of these fields may be accepted from model output. */
public record AdmissionContext(
        Sensitivity sensitivity,
        boolean encryptionAvailable,
        boolean explicitRememberRequest,
        boolean explicitProjectConstraintOrCorrection,
        boolean inferredUserProfile,
        boolean repositoryRebuildable,
        boolean projectDecisionHasReason,
        boolean autoActivateProjectDecisions,
        boolean automaticLearningOptedOut) {
    public AdmissionContext {
        if (sensitivity == null) throw new IllegalArgumentException("sensitivity is required");
    }
}
