package com.codepilot.agent.profile;

import com.codepilot.permission.PermissionMode;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AgentProfiles {
    private AgentProfiles() { }

    public static final AgentProfile CODING = profile("coding", PermissionMode.DEFAULT, Set.of(), Set.of());
    public static final AgentProfile PLAN = profile("plan", PermissionMode.PLAN, Set.of(),
            Set.of("WriteFile", "EditFile"));
    public static final AgentProfile REVIEW = profile("review", PermissionMode.DEFAULT, Set.of(),
            Set.of("WriteFile", "EditFile"));
    public static final AgentProfile SAFE = profile("safe", PermissionMode.DEFAULT,
            Set.of("ReadFile", "Glob", "Grep", "ToolSearch"), Set.of());
    public static final AgentProfile EVALUATION = profile("evaluation", PermissionMode.DEFAULT,
            Set.of("ReadFile", "Glob", "Grep", "Bash", "ToolSearch"),
            Set.of("WriteFile", "EditFile"));

    private static final Map<String, AgentProfile> BUILTINS = Map.of(
            CODING.id(), CODING, PLAN.id(), PLAN, REVIEW.id(), REVIEW,
            SAFE.id(), SAFE, EVALUATION.id(), EVALUATION);

    public static AgentProfile require(String id) {
        AgentProfile profile = BUILTINS.get(id);
        if (profile == null) throw new IllegalArgumentException("Unknown agent profile: " + id);
        return profile;
    }

    public static List<AgentProfile> list() { return BUILTINS.values().stream()
            .sorted(java.util.Comparator.comparing(AgentProfile::id)).toList(); }

    public static AgentProfile forSubAgent(String name) {
        return switch (name == null ? "" : name) {
            case "plan" -> PLAN;
            case "explore", "review" -> REVIEW;
            default -> CODING;
        };
    }

    private static AgentProfile profile(String id, PermissionMode mode,
                                        Set<String> allow, Set<String> deny) {
        return new AgentProfile(id, mode, allow, deny, List.of(), "", 0);
    }
}
