package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.teams.TeamManager;
import com.codepilot.runtime.spi.ToolContributor;

import java.util.Set;

public final class TeamPlugin implements CodePilotPlugin {
    private final TeamManager teams;
    public TeamPlugin(TeamManager teams) { this.teams = java.util.Objects.requireNonNull(teams, "teams"); }
    public PluginDescriptor descriptor() { return new PluginDescriptor("team", "1.0.0",
              Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(TeamManager.class), "1.0.0", true),
                        new CapabilityOffer(new CapabilityKey(ToolContributor.class, "team-tools"), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        context.registerProvider(ToolContributor.class, "team-tools", new ToolContributor() {
            public String id() { return "team-tools"; }
            public java.util.Set<com.codepilot.tool.ToolCategory> requestedPermissions() {
                return java.util.EnumSet.allOf(com.codepilot.tool.ToolCategory.class);
            }
            public java.util.List<? extends com.codepilot.tool.Tool> contribute(ServiceScope agentScope) {
                return java.util.List.of(new com.codepilot.teams.TeamTools.TeamCreateTool(teams),
                        new com.codepilot.teams.TeamTools.TeamDeleteTool(teams),
                        new com.codepilot.teams.TeamTools.SendMessageTool(teams, "lead"));
            }
        });
        context.registerSingleton(TeamManager.class, teams);
        return Registration.once(teams::closeAll);
    }
}
