package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryAdmissionPolicyTest {
    private final MemoryAdmissionPolicy policy = new MemoryAdmissionPolicy();

    @Test
    void permanentlyRejectsSecretsAndSensitiveContentWithoutEncryption() {
        assertEquals(AdmissionAction.REJECT, policy.decide(candidate(false, MemoryType.FACT),
                context(Sensitivity.SECRET, true)).action());
        assertEquals("secret-forbidden", policy.decide(candidate(false, MemoryType.FACT),
                context(Sensitivity.SECRET, true)).reasonCode());
        assertEquals("sensitive-encryption-required", policy.decide(candidate(false, MemoryType.FACT),
                context(Sensitivity.SENSITIVE, false)).reasonCode());
    }

    @Test
    void routesProceduresAndHonorsOptOut() {
        AdmissionContext allowed = new AdmissionContext(Sensitivity.INTERNAL, false,
                false, false, false, false, false, false, false);
        assertEquals(AdmissionAction.ROUTE_TO_SKILL, policy.decide(candidate(true, MemoryType.FACT), allowed).action());

        AdmissionContext optedOut = new AdmissionContext(Sensitivity.INTERNAL, false,
                false, false, false, false, false, false, true);
        assertEquals("automatic-learning-opted-out", policy.decide(candidate(true, MemoryType.FACT), optedOut).reasonCode());
    }

    @Test
    void keepsInferredProfilesPendingAndRejectsRepositoryCopies() {
        AdmissionContext inferred = new AdmissionContext(Sensitivity.INTERNAL, false,
                false, false, true, false, false, false, false);
        assertEquals(AdmissionAction.PENDING_CONFIRMATION, policy.decide(candidate(false, MemoryType.PREFERENCE), inferred).action());

        AdmissionContext rebuildable = new AdmissionContext(Sensitivity.INTERNAL, false,
                false, false, false, true, false, false, false);
        assertEquals("repository-rebuildable", policy.decide(candidate(false, MemoryType.FACT), rebuildable).reasonCode());
    }

    @Test
    void activatesExplicitUserRequestOnlyWithUserEvidence() {
        AdmissionContext explicit = new AdmissionContext(Sensitivity.INTERNAL, false,
                true, false, false, false, false, false, false);
        assertEquals(AdmissionAction.ACTIVATE, policy.decide(candidate(false, MemoryType.PREFERENCE), explicit).action());

        ValidatedCandidate toolOnly = new ValidatedCandidate(
                candidate(false, MemoryType.PREFERENCE).candidate(), Map.of(1L, EvidenceAuthority.TOOL), false);
        assertEquals("explicit-request-without-user-evidence", policy.decide(toolOnly, explicit).reasonCode());
    }

    private static AdmissionContext context(Sensitivity sensitivity, boolean encryption) {
        return new AdmissionContext(sensitivity, encryption,
                false, false, false, false, false, false, false);
    }

    private static ValidatedCandidate candidate(boolean procedure, MemoryType type) {
        MemoryCandidate candidate = new MemoryCandidate("candidate", MemoryScope.USER, type,
                "title", "one claim", List.of(1L), null, 0.8, procedure);
        return new ValidatedCandidate(candidate, Map.of(1L, EvidenceAuthority.USER), true);
    }
}
