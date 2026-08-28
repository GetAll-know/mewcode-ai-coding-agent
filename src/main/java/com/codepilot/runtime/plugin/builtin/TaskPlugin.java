package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.task.TaskList;
import com.codepilot.task.TaskTools;
import com.codepilot.runtime.spi.ToolContributor;

import java.util.Set;

public final class TaskPlugin implements CodePilotPlugin {
    private final String workDir;
    public TaskPlugin(String workDir) { this.workDir = workDir; }
    public PluginDescriptor descriptor() { return new PluginDescriptor("task", "1.0.0",
              Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(TaskList.class), "1.0.0", true),
                        new CapabilityOffer(new CapabilityKey(ToolContributor.class, "task-tools"), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        var tasks = new TaskList("default", workDir);
        context.registerSingleton(TaskList.class, tasks);
        context.registerProvider(ToolContributor.class, "task-tools", new ToolContributor() {
            public String id() { return "task-tools"; }
            public java.util.Set<com.codepilot.tool.ToolCategory> requestedPermissions() {
                return java.util.EnumSet.allOf(com.codepilot.tool.ToolCategory.class);
            }
            public java.util.List<? extends com.codepilot.tool.Tool> contribute(ServiceScope agentScope) {
                return java.util.List.of(new TaskTools.TaskCreateTool(tasks),
                        new TaskTools.TaskGetTool(tasks), new TaskTools.TaskListTool(tasks),
                        new TaskTools.TaskClaimTool(tasks), new TaskTools.TaskUpdateTool(tasks));
            }
        });
        return Registration.noop();
    }
}
