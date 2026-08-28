package com.mewcode.runtime.plugin.builtin;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;
import com.mewcode.runtime.plugin.*;
import com.mewcode.subagent.AgentTool;
import com.mewcode.task.TaskList;
import com.mewcode.teams.TeamManager;
import com.mewcode.worktree.WorktreeManager;
import com.mewcode.runtime.spi.AgentToolRegistryFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertTrue;

class CapabilityPluginIsolationTest {
    @TempDir Path temp;

    @Test void taskTeamAndWorktreePluginsMountIndependently() throws Exception {
        assertService(List.of(new CoreToolsPlugin(), new TaskPlugin(temp.toString())), TaskList.class);
        assertService(List.of(new CoreToolsPlugin(), new TeamPlugin(new TeamManager())), TeamManager.class);
        assertService(List.of(new CoreToolsPlugin(), new WorktreePlugin(temp.toString(), "session")), WorktreeManager.class);
    }

    @Test void subagentPluginMountsWithOnlyDeclaredDependencies() throws Exception {
        var provider = new ProviderConfig(); provider.setProtocol("test"); provider.setName("test");
        MewCodePlugin llm = new MewCodePlugin() {
            public PluginDescriptor descriptor() { return PluginDescriptor.of("llm-provider", "1.0.0"); }
            public CapabilityManifest capabilities() {
                return new CapabilityManifest(java.util.Set.of(new CapabilityOffer(
                        CapabilityKey.of(LlmClient.class), "1.0.0", true)), java.util.Set.of());
            }
            public Registration mount(PluginContext context) {
                LlmClient client = (conversation, tools) -> new LinkedBlockingQueue<>();
                return context.registerSingleton(LlmClient.class, client);
            }
        };
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("subagent-isolation");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(new CoreToolsPlugin(), llm, new TeamPlugin(new TeamManager()),
                    new WorktreePlugin(temp.toString(), "session"),
                    new PermissionPlugin(temp, com.mewcode.permission.PermissionMode.DEFAULT),
                    new SubagentPlugin(provider, ignored -> { })));
            var factory = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow();
            try (var tools = factory.create(scope.child("agent", ScopeType.AGENT))) {
                assertTrue(tools.registry().listTools().stream().anyMatch(AgentTool.class::isInstance));
            }
        } finally {
            manager.close();
        }
    }

    private <T> void assertService(List<? extends MewCodePlugin> plugins, Class<T> type) throws Exception {
        var services = new ServiceRegistry(); var scope = ServiceScope.global(type.getSimpleName());
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try { manager.mountAll(plugins); assertTrue(services.findSingleton(scope, type).isPresent()); }
        finally { manager.close(); }
    }
}
