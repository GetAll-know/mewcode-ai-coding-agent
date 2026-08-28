package com.mewcode.runtime.plugin.builtin;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;
import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ScopeType;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.runtime.spi.AgentFactory;
import com.mewcode.runtime.spi.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRuntimePluginTest {
    @TempDir Path temp;

    @Test
    void factoryRequiresAnOpenSessionAndBindsItsIdentity() throws Exception {
        var provider = new ProviderConfig();
        provider.setName("contract-provider");
        provider.setProtocol("openai");
        provider.setModel("contract-model");
        LlmClient client = (conversation, tools) -> new LinkedBlockingQueue<>();
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("agent-contract");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        manager.mountAll(List.of(
                new LlmProviderPlugin(provider, "", (ignored, prompt) -> client),
                new CoreToolsPlugin(),
                new PermissionPlugin(temp, com.mewcode.permission.PermissionMode.DEFAULT),
                new HookPlugin(List.of()),
                new SessionPlugin(temp.toString()),
                new AgentRuntimePlugin(provider)));
        var factory = services.findSingleton(scope, AgentFactory.class).orElseThrow();
        var agentScope = scope.child("agent-a", ScopeType.AGENT);

        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> factory.create(new AgentFactory.Request(agentScope, "session-a")));
        assertTrue(missing.getMessage().contains("session is not open"));

        services.findSingleton(scope, SessionFactory.class).orElseThrow()
                .open("session-a", false);
        var agent = factory.create(new AgentFactory.Request(agentScope, "session-a"));
        services.findSingleton(scope, SessionFactory.class).orElseThrow()
                .open("session-b", false);
        var second = factory.create(new AgentFactory.Request(
                scope.child("agent-b", ScopeType.AGENT), "session-b"));

        assertEquals("session-a", agent.getSessionId());
        assertTrue(agent.getHookEngine() != null);
        assertNotSame(agent.getRegistry(), second.getRegistry());
        assertNotSame(agent.getRegistry().get("ReadFile"), second.getRegistry().get("ReadFile"));
        agent.close();
        assertEquals(6, second.getRegistry().listTools().size());
        second.close();
        manager.close();
    }
}
