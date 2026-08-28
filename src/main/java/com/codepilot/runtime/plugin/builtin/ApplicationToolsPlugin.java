package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.ProviderConfig;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.permission.PermissionMode;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.ToolContributor;
import com.codepilot.subagent.AgentTool;
import com.codepilot.subagent.SubAgentProgress;
import com.codepilot.subagent.SubAgentTaskManager;
import com.codepilot.task.TaskList;
import com.codepilot.teams.TeamManager;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.impl.AskUserTool;
import com.codepilot.tool.impl.ToolSearchTool;
import com.codepilot.worktree.WorktreeManager;

import java.util.Set;
import java.util.function.Consumer;

/** Application tool contribution; concrete tool construction stays outside the UI. */
public final class ApplicationToolsPlugin implements CodePilotPlugin {
    public record Services(SubAgentTaskManager subAgentTasks, TaskList taskList,
                           WorktreeManager worktrees) {
        public AskUserTool askUserTool(ToolRegistry registry) {
            return tool(registry, AskUserTool.class);
        }
        public AgentTool agentTool(ToolRegistry registry) {
            return tool(registry, AgentTool.class);
        }
        private static <T> T tool(ToolRegistry registry, Class<T> type) {
            return registry.listTools().stream().filter(type::isInstance).map(type::cast)
                    .findFirst().orElseThrow(() -> new IllegalStateException(
                            "Agent tool missing: " + type.getName()));
        }
    }

    private final String workDir;
    private final String sessionId;
    private final ProviderConfig provider;
    private final TeamManager teams;
    private final Consumer<SubAgentProgress> progress;

    public ApplicationToolsPlugin(String workDir, String sessionId, ProviderConfig provider,
                                  TeamManager teams, Consumer<SubAgentProgress> progress) {
        this.workDir = workDir; this.sessionId = sessionId; this.provider = provider;
        this.teams = teams; this.progress = progress;
    }

    public PluginDescriptor descriptor() {
        return new PluginDescriptor("application-tools", "1.0.0",
                Set.of(), Set.of(),
                  Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(new CapabilityKey(ToolContributor.class, "application-tools"), "1.0.0", true),
                        new CapabilityOffer(CapabilityKey.of(Services.class), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(PermissionChecker.class)),
                        CapabilityRequirement.required(CapabilityKey.of(SubAgentTaskManager.class)),
                        CapabilityRequirement.required(CapabilityKey.of(WorktreeManager.class)),
                        CapabilityRequirement.required(CapabilityKey.of(TaskList.class)),
                        CapabilityRequirement.required(CapabilityKey.of(TeamManager.class)))));
    }

    public Registration mount(PluginContext context) {
        PermissionChecker permissions = context.findSingleton(PermissionChecker.class).orElseThrow();
        String protocol = provider.getProtocol();
        context.registerProvider(ToolContributor.class, "application-tools", new ToolContributor() {
            public String id() { return "application-tools"; }
            public java.util.Set<com.codepilot.tool.ToolCategory> requestedPermissions() {
                return java.util.EnumSet.allOf(com.codepilot.tool.ToolCategory.class);
            }
            public java.util.List<? extends com.codepilot.tool.Tool> contribute(Context contribution) {
                var exitPlan = new com.codepilot.tool.impl.ExitPlanModeTool();
                exitPlan.setIsPlanMode(() -> permissions.getMode() == PermissionMode.PLAN);
                exitPlan.setPlanExists(com.codepilot.plan.PlanFile::planExists);
                return java.util.List.of(new ToolSearchTool(contribution.registry(), protocol),
                        exitPlan, new AskUserTool());
            }
        });
        SubAgentTaskManager taskManager = context.findSingleton(SubAgentTaskManager.class).orElseThrow();
        WorktreeManager worktrees = context.findSingleton(WorktreeManager.class).orElseThrow();
        TaskList tasks = context.findSingleton(TaskList.class).orElseThrow();
        context.registerSingleton(Services.class,
                new Services(taskManager, tasks, worktrees));
        return Registration.noop();
    }
}
