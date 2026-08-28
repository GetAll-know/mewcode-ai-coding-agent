package com.codepilot.runtime.plugin;

import java.util.Objects;

/** Identity and parent link for a service lookup layer. */
public record ServiceScope(String id, ScopeType type, ServiceScope parent) {
    public ServiceScope {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("scope id is required");
        Objects.requireNonNull(type, "type");
        if (parent != null && type.ordinal() <= parent.type().ordinal()) {
            throw new IllegalArgumentException("child scope must be narrower than parent scope");
        }
    }

    public static ServiceScope global(String id) {
        return new ServiceScope(id, ScopeType.GLOBAL, null);
    }

    public ServiceScope child(String childId, ScopeType childType) {
        return new ServiceScope(childId, childType, this);
    }
}
