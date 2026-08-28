package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;

/** Deterministic V1 admission gate. It does not perform deduplication or mutate storage. */
public final class MemoryAdmissionPolicy {
    public AdmissionDecision decide(ValidatedCandidate validated, AdmissionContext context) {
        if (validated == null || context == null) throw new IllegalArgumentException("candidate and context are required");
        MemoryCandidate candidate = validated.candidate();
        if (context.sensitivity() == Sensitivity.SECRET) return reject("secret-forbidden");
        if (context.sensitivity() == Sensitivity.SENSITIVE && !context.encryptionAvailable()) {
            return reject("sensitive-encryption-required");
        }
        if (candidate.procedureCandidate()) {
            return context.automaticLearningOptedOut()
                    ? reject("automatic-learning-opted-out")
                    : new AdmissionDecision(AdmissionAction.ROUTE_TO_SKILL, "procedure-owned-by-skill");
        }
        if (context.repositoryRebuildable()) return reject("repository-rebuildable");
        if (context.inferredUserProfile()) {
            return new AdmissionDecision(AdmissionAction.PENDING_CONFIRMATION, "inferred-user-profile");
        }
        if (context.explicitRememberRequest()) {
            return validated.hasUserEvidence()
                    ? activate("explicit-remember")
                    : reject("explicit-request-without-user-evidence");
        }
        if (context.explicitProjectConstraintOrCorrection()) {
            return validated.hasUserEvidence()
                    ? activate("explicit-project-constraint-or-correction")
                    : reject("explicit-project-claim-without-user-evidence");
        }
        if (candidate.proposedType() == MemoryType.DECISION && context.projectDecisionHasReason()) {
            return context.autoActivateProjectDecisions()
                    ? activate("supported-project-decision")
                    : new AdmissionDecision(AdmissionAction.PENDING_CONFIRMATION, "project-decision-needs-confirmation");
        }
        if (candidate.proposedType() == MemoryType.EPISODE) {
            return candidate.validUntil() == null
                    ? reject("episode-requires-expiry")
                    : activate("bounded-episode");
        }
        return new AdmissionDecision(AdmissionAction.PENDING_CONFIRMATION, "automatic-candidate-needs-confirmation");
    }

    private static AdmissionDecision reject(String reason) {
        return new AdmissionDecision(AdmissionAction.REJECT, reason);
    }

    private static AdmissionDecision activate(String reason) {
        return new AdmissionDecision(AdmissionAction.ACTIVATE, reason);
    }
}
