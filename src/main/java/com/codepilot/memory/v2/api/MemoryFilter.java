package com.codepilot.memory.v2.api;

import java.util.Set;
import java.util.UUID;

public record MemoryFilter(String scopeKey, Set<MemoryType> types, Set<MemoryStatus> statuses,
                           Set<UUID> ids, int limit, String cursor) {
    public MemoryFilter {
        scopeKey = scopeKey == null ? "" : scopeKey;
        types = types == null ? Set.of() : Set.copyOf(types);
        statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
        ids = ids == null ? Set.of() : Set.copyOf(ids);
        if (limit <= 0) throw new IllegalArgumentException("limit must be positive");
        cursor = cursor == null ? "" : cursor;
    }
}
