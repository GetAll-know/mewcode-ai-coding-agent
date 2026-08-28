package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.McpServerConfig;
import com.codepilot.mcp.McpManager;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.McpConnector;
import com.codepilot.runtime.spi.AgentToolRegistryFactory;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public final class McpPlugin implements CodePilotPlugin {
    private final List<McpServerConfig> servers;
    public McpPlugin(List<McpServerConfig> servers) { this.servers = servers == null ? List.of() : List.copyOf(servers); }
    public PluginDescriptor descriptor() { return new PluginDescriptor("mcp", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(McpConnector.class), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(AgentToolRegistryFactory.class)))));
    }
    public Registration mount(PluginContext context) {
        McpManager manager = new McpManager(servers);
        var toolFactory = context.findSingleton(AgentToolRegistryFactory.class)
                .orElseThrow(() -> new IllegalStateException("Agent tool registry factory missing"));
        var connected = new AtomicReference<McpManager.ConnectResult>();
        var published = new AtomicReference<Registration>();
        McpConnector connector = new McpConnector() {
            public synchronized McpManager.ConnectResult connectAll() {
                var existing = connected.get();
                if (existing != null) return existing;
                var result = manager.connectAll();
                published.set(toolFactory.publishDynamic("mcp", result.tools()));
                connected.set(result);
                return result;
            }
            public void close() {
                var registration = published.getAndSet(null);
                try {
                    if (registration != null) registration.close();
                } catch (Exception failure) {
                    throw new IllegalStateException("failed to remove MCP tools", failure);
                } finally {
                    manager.shutdown();
                }
            }
        };
        context.registerSingleton(McpConnector.class, connector);
        return Registration.once(connector::close);
    }
}
