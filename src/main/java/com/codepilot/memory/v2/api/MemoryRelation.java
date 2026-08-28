package com.codepilot.memory.v2.api;

import java.util.UUID;

public record MemoryRelation(RelationType type, UUID targetId) {
    public MemoryRelation {
        if (type == null) throw new IllegalArgumentException("relation type is required");
        if (targetId == null) throw new IllegalArgumentException("relation target is required");
    }
}
