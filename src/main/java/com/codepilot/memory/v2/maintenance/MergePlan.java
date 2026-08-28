package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.api.MemoryType;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Non-writing merge proposal. Execution remains disabled until the store can atomically create
 * a merged record and supersede every source record.
 */
public record MergePlan(String planId, MemoryType type, List<UUID> sourceMemoryIds,
                        List<String> retainedEvidenceIds, Map<UUID, Long> expectedRevisions,
                        boolean executable) {
    public MergePlan {
        if (planId == null || planId.isBlank()) throw new IllegalArgumentException("planId is required");
        if (type == null) throw new IllegalArgumentException("type is required");
        sourceMemoryIds = sourceMemoryIds == null ? List.of() : List.copyOf(sourceMemoryIds);
        retainedEvidenceIds = retainedEvidenceIds == null ? List.of() : List.copyOf(retainedEvidenceIds);
        expectedRevisions = expectedRevisions == null ? Map.of() : Map.copyOf(expectedRevisions);
        if (sourceMemoryIds.size() < 2) throw new IllegalArgumentException("at least two source memories are required");
        if (!expectedRevisions.keySet().equals(java.util.Set.copyOf(sourceMemoryIds))
                || expectedRevisions.values().stream().anyMatch(value -> value == null || value <= 0)) {
            throw new IllegalArgumentException("every merge source requires a positive expected revision");
        }
    }
}
