package com.codepilot.memory.v2;

public record MemoryRuntimeIdentity(String profileId, String projectId,
                                    String userScopeKey, String projectScopeKey) {
    public MemoryRuntimeIdentity {
        profileId = profileId == null ? "" : profileId;
        projectId = projectId == null ? "" : projectId;
        userScopeKey = userScopeKey == null ? "" : userScopeKey;
        projectScopeKey = projectScopeKey == null ? "" : projectScopeKey;
    }
}
