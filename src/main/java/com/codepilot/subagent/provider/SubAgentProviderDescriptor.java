package com.codepilot.subagent.provider;

import java.util.Set;

public record SubAgentProviderDescriptor(
        String id,
        Set<SubAgentMode> modes,
        Set<SubAgentCapability> capabilities,
        int maxDepth
) {
    public SubAgentProviderDescriptor {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("subagent provider id is required");
        modes = modes == null ? Set.of() : Set.copyOf(modes);
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
        if (maxDepth < 0) throw new IllegalArgumentException("maxDepth must be non-negative");
    }
}
