package com.codepilot.memory.v2.api;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public record MemoryQuery(String profileId, String projectId, String agentId,
                          String sessionId, String turnId, String userQuery,
                          WorkingMemorySnapshot workingMemory, List<ToolActivity> recentTools,
                          Set<UUID> alreadyInjected, Set<String> visibleContentHashes,
                          Set<String> visibleNormalizedKeys, int remainingContextTokens,
                          int modelContextWindow) {
    public MemoryQuery(String profileId, String projectId, String agentId,
                       String sessionId, String turnId, String userQuery,
                       WorkingMemorySnapshot workingMemory, List<ToolActivity> recentTools,
                       Set<UUID> alreadyInjected, Set<String> visibleContentHashes,
                       Set<String> visibleNormalizedKeys, int remainingContextTokens) {
        this(profileId, projectId, agentId, sessionId, turnId, userQuery, workingMemory,
                recentTools, alreadyInjected, visibleContentHashes, visibleNormalizedKeys,
                remainingContextTokens, 0);
    }

    public MemoryQuery {
        profileId = required(profileId, "profileId");
        projectId = projectId == null ? "" : projectId;
        agentId = required(agentId, "agentId");
        sessionId = required(sessionId, "sessionId");
        turnId = required(turnId, "turnId");
        userQuery = userQuery == null ? "" : userQuery;
        workingMemory = workingMemory == null ? WorkingMemorySnapshot.empty() : workingMemory;
        recentTools = recentTools == null ? List.of() : List.copyOf(recentTools);
        alreadyInjected = alreadyInjected == null ? Set.of() : Set.copyOf(alreadyInjected);
        visibleContentHashes = visibleContentHashes == null ? Set.of() : Set.copyOf(visibleContentHashes);
        visibleNormalizedKeys = visibleNormalizedKeys == null ? Set.of() : Set.copyOf(visibleNormalizedKeys);
        if (remainingContextTokens < 0) throw new IllegalArgumentException("remainingContextTokens must be non-negative");
        if (modelContextWindow < 0) throw new IllegalArgumentException("modelContextWindow must be non-negative");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
