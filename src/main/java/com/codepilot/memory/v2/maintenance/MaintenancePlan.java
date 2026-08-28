package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.api.MemoryType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Low-sensitivity dry-run output. It deliberately contains no memory title or body. */
public record MaintenancePlan(String planId, String policyVersion, Instant asOf,
                              List<ArchiveItem> archiveItems) {
    public MaintenancePlan {
        planId = required(planId, "planId");
        policyVersion = required(policyVersion, "policyVersion");
        if (asOf == null) throw new IllegalArgumentException("asOf is required");
        archiveItems = archiveItems == null ? List.of() : List.copyOf(archiveItems);
    }

    public int actionCount() { return archiveItems.size(); }

    public record ArchiveItem(UUID memoryId, long expectedRevision, MemoryType type,
                              ArchiveReason reason, Instant eligibleAt) {
        public ArchiveItem {
            if (memoryId == null || type == null || reason == null || eligibleAt == null) {
                throw new IllegalArgumentException("archive item fields are required");
            }
            if (expectedRevision <= 0) throw new IllegalArgumentException("expectedRevision must be positive");
        }
    }

    public enum ArchiveReason { VALIDITY_EXPIRED, INACTIVITY_RETENTION_ELAPSED, LOW_HEALTH }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
