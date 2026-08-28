package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.ToolContributor;
import com.codepilot.worktree.WorktreeManager;

import java.util.List;
import java.util.Set;

public final class WorktreePlugin implements CodePilotPlugin {
    private final String workDir;
    private final String sessionId;
    public WorktreePlugin(String workDir, String sessionId) { this.workDir = workDir; this.sessionId = sessionId; }
    public PluginDescriptor descriptor() { return new PluginDescriptor("worktree", "1.0.0",
              Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(WorktreeManager.class), "1.0.0", true),
                        new CapabilityOffer(new CapabilityKey(ToolContributor.class, "worktree-tools"), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        var worktrees = new WorktreeManager(workDir, List.of(), 720);
        context.registerProvider(ToolContributor.class, "worktree-tools", new ToolContributor() {
            public String id() { return "worktree-tools"; }
            public java.util.Set<com.codepilot.tool.ToolCategory> requestedPermissions() {
                return java.util.EnumSet.allOf(com.codepilot.tool.ToolCategory.class);
            }
            public java.util.List<? extends com.codepilot.tool.Tool> contribute(ServiceScope agentScope) {
                return java.util.List.of(new com.codepilot.tool.impl.EnterWorktreeTool(worktrees, sessionId),
                        new com.codepilot.tool.impl.ExitWorktreeTool(worktrees),
                        new com.codepilot.tool.impl.CheckWorktreeConflictsTool(worktrees));
            }
        });
        var saved = com.codepilot.worktree.WorktreeSessionStore.load(workDir);
        if (saved != null && java.nio.file.Files.isDirectory(java.nio.file.Path.of(saved.worktreePath())))
            com.codepilot.worktree.WorktreeSessionStore.restoreSession(saved);
        context.registerSingleton(WorktreeManager.class, worktrees);
        return Registration.noop();
    }
}
