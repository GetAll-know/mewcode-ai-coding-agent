package com.codepilot.runtime.spi;

import com.codepilot.memory.v2.api.ToolActivity;
import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import com.codepilot.runtime.plugin.ServiceScope;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-model-request context contribution; implementations must not retain agent state. */
public interface TurnContextContributor {
    String id();
    int order();
    Contribution contribute(ServiceScope agentScope, Request request) throws Exception;

    record Request(String profileId, String projectId, String agentId, String sessionId,
                   String turnId, String userQuery, WorkingMemorySnapshot workingMemory,
                   List<ToolActivity> recentTools, Set<String> alreadyInjectedIds,
                   Set<String> visibleContentHashes, Set<String> visibleNormalizedKeys,
                   int remainingContextTokens, Map<String, Object> attributes) {
        public Request {
            profileId = text(profileId);
            projectId = text(projectId);
            agentId = text(agentId);
            sessionId = text(sessionId);
            turnId = text(turnId);
            userQuery = text(userQuery);
            workingMemory = workingMemory == null ? WorkingMemorySnapshot.empty() : workingMemory;
            recentTools = recentTools == null ? List.of() : List.copyOf(recentTools);
            alreadyInjectedIds = alreadyInjectedIds == null ? Set.of() : Set.copyOf(alreadyInjectedIds);
            visibleContentHashes = visibleContentHashes == null ? Set.of() : Set.copyOf(visibleContentHashes);
            visibleNormalizedKeys = visibleNormalizedKeys == null ? Set.of() : Set.copyOf(visibleNormalizedKeys);
            if (remainingContextTokens < 0) throw new IllegalArgumentException("remainingContextTokens must be non-negative");
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
        private static String text(String value) { return value == null ? "" : value; }
    }

    record Contribution(String content, Set<String> itemIds, int tokenCount,
                        String policyVersion, String degradedReason) {
        public Contribution {
            content = content == null ? "" : content;
            itemIds = itemIds == null ? Set.of() : Set.copyOf(itemIds);
            if (tokenCount < 0) throw new IllegalArgumentException("tokenCount must be non-negative");
            policyVersion = policyVersion == null ? "" : policyVersion;
            degradedReason = degradedReason == null ? "" : degradedReason;
        }
        public static Contribution empty(String policyVersion) {
            return new Contribution("", Set.of(), 0, policyVersion, "");
        }
    }
}
