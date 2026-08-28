package com.codepilot.memory.v2.api;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public record MemoryContext(String rendered, List<RecalledMemory> items, Set<UUID> memoryIds,
                            int tokenCount, String policyVersion, String degradedReason) {
    public MemoryContext {
        rendered = rendered == null ? "" : rendered;
        items = items == null ? List.of() : List.copyOf(items);
        memoryIds = memoryIds == null ? Set.of() : Set.copyOf(memoryIds);
        if (tokenCount < 0) throw new IllegalArgumentException("tokenCount must be non-negative");
        policyVersion = policyVersion == null ? "" : policyVersion;
        degradedReason = degradedReason == null ? "" : degradedReason;
    }

    public static MemoryContext empty(String policyVersion) {
        return new MemoryContext("", List.of(), Set.of(), 0, policyVersion, "");
    }
}
