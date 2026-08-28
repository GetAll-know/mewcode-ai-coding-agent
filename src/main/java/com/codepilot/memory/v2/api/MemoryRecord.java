package com.codepilot.memory.v2.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Immutable current projection of one atomic long-term memory claim. */
public record MemoryRecord(
        UUID id, long revision, MemoryScope scope, String scopeKey,
        MemoryType type, MemoryStatus status, String title, String content,
        String normalizedKey, double importance, double confidence,
        Instant validFrom, Instant validUntil, Instant createdAt, Instant updatedAt,
        Instant lastInjectedAt, long injectionCount, List<EvidenceRef> evidenceSet,
        List<MemoryRelation> relations, Sensitivity sensitivity, String contentHash,
        Map<String, String> metadata) {
    public MemoryRecord {
        if (id == null) throw new IllegalArgumentException("id is required");
        if (revision <= 0) throw new IllegalArgumentException("revision must be positive");
        if (scope == null) throw new IllegalArgumentException("scope is required");
        scopeKey = required(scopeKey, "scopeKey");
        if (type == null || status == null) throw new IllegalArgumentException("type and status are required");
        title = required(title, "title");
        content = required(content, "content");
        normalizedKey = required(normalizedKey, "normalizedKey");
        unit(importance, "importance");
        unit(confidence, "confidence");
        if (validFrom == null || createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("memory timestamps are required");
        }
        if (validUntil != null && validUntil.isBefore(validFrom)) {
            throw new IllegalArgumentException("validUntil cannot precede validFrom");
        }
        if (injectionCount < 0) throw new IllegalArgumentException("injectionCount must be non-negative");
        evidenceSet = evidenceSet == null ? List.of() : List.copyOf(evidenceSet);
        relations = relations == null ? List.of() : List.copyOf(relations);
        sensitivity = sensitivity == null ? Sensitivity.INTERNAL : sensitivity;
        if (sensitivity == Sensitivity.SECRET) throw new IllegalArgumentException("SECRET memory is forbidden");
        contentHash = required(contentHash, "contentHash");
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public boolean activeAt(Instant time) {
        return status == MemoryStatus.ACTIVE && !validFrom.isAfter(time)
                && (validUntil == null || validUntil.isAfter(time));
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static void unit(double value, String field) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(field + " must be between 0 and 1");
        }
    }
}
