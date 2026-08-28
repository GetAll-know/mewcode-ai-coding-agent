package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryType;

import java.time.Instant;
import java.util.List;

/** Untrusted extractor output after structural parsing but before host validation. */
public record MemoryCandidate(
        String temporaryId,
        MemoryScope proposedScope,
        MemoryType proposedType,
        String title,
        String atomicClaim,
        List<Long> evidenceEventSeqs,
        Instant validUntil,
        double confidence,
        boolean procedureCandidate) {
    public MemoryCandidate {
        temporaryId = required(temporaryId, "temporaryId");
        if (proposedScope == null || proposedType == null) {
            throw new IllegalArgumentException("proposedScope and proposedType are required");
        }
        title = required(title, "title");
        atomicClaim = required(atomicClaim, "atomicClaim");
        evidenceEventSeqs = evidenceEventSeqs == null ? List.of() : List.copyOf(evidenceEventSeqs);
        if (evidenceEventSeqs.isEmpty()
                || evidenceEventSeqs.stream().anyMatch(value -> value == null || value < 0)) {
            throw new IllegalArgumentException("evidenceEventSeqs must contain non-negative values");
        }
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
