package com.codepilot.memory.v2.outbox;

import java.util.List;

/** Sanitized procedure candidate handed off to Skill Evolution. */
public record ProcedureCandidate(
        String procedureCandidateId,
        String sessionId,
        String scopeKey,
        String extractorVersion,
        String evidenceHash,
        List<Long> evidenceEventSequences,
        String procedureClaim,
        String applicability,
        String failureBoundary) {
    public ProcedureCandidate {
        procedureCandidateId = bounded(procedureCandidateId, "procedureCandidateId", 128);
        sessionId = bounded(sessionId, "sessionId", 256);
        scopeKey = bounded(scopeKey, "scopeKey", 256);
        extractorVersion = bounded(extractorVersion, "extractorVersion", 128);
        evidenceHash = bounded(evidenceHash, "evidenceHash", 256);
        evidenceEventSequences = evidenceEventSequences == null ? List.of() : List.copyOf(evidenceEventSequences);
        if (evidenceEventSequences.isEmpty()
                || evidenceEventSequences.stream().anyMatch(value -> value == null || value < 0)) {
            throw new IllegalArgumentException("evidenceEventSequences must contain non-negative values");
        }
        if (evidenceEventSequences.size() > 64 || new java.util.HashSet<>(evidenceEventSequences).size()
                != evidenceEventSequences.size()) {
            throw new IllegalArgumentException("evidenceEventSequences must be unique and contain at most 64 values");
        }
        procedureClaim = bounded(procedureClaim, "procedureClaim", 4_000);
        applicability = bounded(applicability, "applicability", 2_000);
        failureBoundary = bounded(failureBoundary, "failureBoundary", 2_000);
        rejectSensitive(procedureClaim);
        rejectSensitive(applicability);
        rejectSensitive(failureBoundary);
    }

    public String idempotencyKey() {
        return procedureCandidateId + "\u001f" + extractorVersion + "\u001f" + evidenceHash;
    }

    private static String bounded(String value, String field, int maxCharacters) {
        String result = required(value, field);
        if (result.length() > maxCharacters) throw new IllegalArgumentException(field + " is too long");
        return result;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static void rejectSensitive(String value) {
        if (value.contains("[REDACTED]") || com.codepilot.security.SensitiveText.redact(value).hitCount() > 0) {
            throw new IllegalArgumentException("procedure candidate contains sensitive or redacted content");
        }
    }
}
