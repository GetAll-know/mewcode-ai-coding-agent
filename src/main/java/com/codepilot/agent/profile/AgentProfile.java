package com.codepilot.agent.profile;

import com.codepilot.permission.PermissionMode;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public record AgentProfile(
        String id,
        PermissionMode permissionMode,
        Set<String> allowedTools,
        Set<String> deniedTools,
        List<String> plugins,
        String provider,
        int maxIterations
) {
    public AgentProfile {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("profile id is required");
        if (permissionMode == null) throw new IllegalArgumentException("permission mode is required");
        allowedTools = allowedTools == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(allowedTools));
        deniedTools = deniedTools == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(deniedTools));
        plugins = plugins == null ? List.of() : List.copyOf(plugins);
        provider = provider == null ? "" : provider;
        if (maxIterations < 0) throw new IllegalArgumentException("maxIterations must be non-negative");
        var overlap = new LinkedHashSet<>(allowedTools);
        overlap.retainAll(deniedTools);
        if (!overlap.isEmpty()) throw new IllegalArgumentException("tools cannot be both allowed and denied: " + overlap);
    }

    public AgentProfile narrowWith(AgentProfile child) {
        Set<String> allow;
        if (allowedTools.isEmpty()) allow = child.allowedTools;
        else if (child.allowedTools.isEmpty()) allow = allowedTools;
        else {
            var intersection = new LinkedHashSet<>(allowedTools);
            intersection.retainAll(child.allowedTools);
            allow = Set.copyOf(intersection);
        }
        var deny = new LinkedHashSet<>(deniedTools);
        deny.addAll(child.deniedTools);
        return new AgentProfile(child.id, child.permissionMode, allow, deny,
                child.plugins, child.provider,
                child.maxIterations > 0 ? child.maxIterations : maxIterations);
    }
}
