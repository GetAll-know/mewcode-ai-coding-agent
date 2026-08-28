package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.runtime.plugin.*;
import com.codepilot.subagent.*;
import com.codepilot.teams.TeamManager;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.runtime.spi.ToolContributor;
import com.codepilot.worktree.WorktreeManager;

import java.util.Set;
import java.util.function.Consumer;

public final class SubagentPlugin implements CodePilotPlugin {
    private final ProviderConfig provider;
    private final Consumer<SubAgentProgress> progress;
    public SubagentPlugin(ProviderConfig provider, Consumer<SubAgentProgress> progress) {
        this.provider = provider; this.progress = progress;
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("subagent", "1.0.0",
              Set.of(), Set.of(),
              Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(SubAgentTaskManager.class), "1.0.0", true),
                        new CapabilityOffer(new CapabilityKey(ToolContributor.class, "subagent-tools"), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(LlmClient.class)),
                        CapabilityRequirement.required(CapabilityKey.of(
                                com.codepilot.permission.PermissionChecker.class)),
                        CapabilityRequirement.required(CapabilityKey.of(TeamManager.class)),
                        CapabilityRequirement.required(CapabilityKey.of(WorktreeManager.class)))));
    }
    public Registration mount(PluginContext context) {
        LlmClient client = context.findSingleton(LlmClient.class).orElseThrow();
        var permissions = context.findSingleton(com.codepilot.permission.PermissionChecker.class)
                .orElseThrow();
        var taskManager = new SubAgentTaskManager();
        var teams = context.findSingleton(TeamManager.class).orElseThrow();
        var worktrees = context.findSingleton(WorktreeManager.class).orElseThrow();
        context.registerProvider(ToolContributor.class, "subagent-tools", new ToolContributor() {
            public String id() { return "subagent-tools"; }
            public java.util.Set<com.codepilot.tool.ToolCategory> requestedPermissions() {
                return java.util.EnumSet.allOf(com.codepilot.tool.ToolCategory.class);
            }
            public java.util.List<? extends com.codepilot.tool.Tool> contribute(Context contribution) {
                var agentTool = new AgentTool(client, contribution.registry(), provider.getProtocol(), provider);
                agentTool.setProgressListener(progress);
                agentTool.setTaskManager(taskManager);
                agentTool.setPermissionChecker(permissions);
                agentTool.setTeamManager(teams);
                agentTool.setWorktreeManager(worktrees);
                return java.util.List.of(agentTool);
            }
        });
        context.registerSingleton(SubAgentTaskManager.class, taskManager);
        return Registration.once(taskManager::closeAll);
    }
}
