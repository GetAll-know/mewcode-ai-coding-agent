package com.mewcode.runtime.plugin.builtin;

import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.runtime.spi.McpConnector;
import com.mewcode.runtime.spi.AgentToolRegistryFactory;
import com.mewcode.runtime.plugin.ScopeType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class McpPluginTest {
    @Test
    void pluginOwnsIdempotentConnectionToolContributionAndShutdown() throws Exception {
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("mcp-plugin");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(new CoreToolsPlugin(), new McpPlugin(List.of())));
            var connector = services.findSingleton(scope, McpConnector.class).orElseThrow();
            var first = connector.connectAll();
            var second = connector.connectAll();
            assertSame(first, second);
            assertEquals(0, first.tools().size());
            var tools = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow()
                    .create(scope.child("agent-mcp", ScopeType.AGENT));
            assertEquals(6, tools.registry().listTools().size());
            tools.close();
        } finally {
            manager.close();
        }
    }
}
