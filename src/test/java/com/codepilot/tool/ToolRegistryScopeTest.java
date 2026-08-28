package com.codepilot.tool;

import com.codepilot.runtime.plugin.ScopeType;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryScopeTest {
    @Test
    void openAiSchemaFallsBackToToolContractFields() {
        var registry = new ToolRegistry();
        registry.register(new Tool() {
            public String name() { return "write"; }
            public String description() { return "write a file"; }
            public ToolCategory category() { return ToolCategory.WRITE; }
            public Map<String, Object> schema() {
                return Map.of("input_schema", Map.of("type", "object"));
            }
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        });

        Map<String, Object> schema = registry.getAllSchemas("openai").getFirst();

        assertEquals("write", schema.get("name"));
        assertEquals("write a file", schema.get("description"));
        assertEquals(Map.of("type", "object"), schema.get("parameters"));
    }

    @Test
    void resolvesGlobalProfileAndAgentDefinitionsWithoutCrossAgentLeakage() {
        var registry = new ToolRegistry();
        registry.register(tool("shared", "global", false));
        var profile = registry.createScope("coding", ScopeType.PROFILE, registry.globalScope());
        var agentA = registry.createScope("agent-a", ScopeType.AGENT, profile);
        var agentB = registry.createScope("agent-b", ScopeType.AGENT, profile);
        registry.register(agentA, tool("shared", "private-a", false));
        registry.register(agentA, tool("private", "only-a", false));

        assertEquals("private-a", registry.get(agentA, "shared").execute(Map.of()).output());
        assertEquals("global", registry.get(agentB, "shared").execute(Map.of()).output());
        assertNull(registry.get(agentB, "private"));
    }

    @Test
    void inheritedRestrictionsOnlyNarrowAndMatchSchemaVisibility() {
        var registry = new ToolRegistry();
        registry.register(tool("read", "read", false));
        registry.register(tool("write", "write", false));
        var profile = registry.createScope("safe", ScopeType.PROFILE, registry.globalScope());
        var agent = registry.createScope("agent", ScopeType.AGENT, profile);
        registry.restrict(profile, Set.of("read"), Set.of());
        registry.restrict(agent, Set.of("read", "write"), Set.of());

        assertNotNull(registry.get(agent, "read"));
        assertNull(registry.get(agent, "write"));
        assertEquals(1, registry.getAllSchemas("anthropic", agent).size());
        assertEquals("read", registry.getAllSchemas("anthropic", agent).getFirst().get("name"));
    }

    @Test
    void discoveryAndRegistrationLifetimeAreScoped() throws Exception {
        var registry = new ToolRegistry();
        var registration = registry.register(tool("deferred", "ok", true));
        var profile = registry.createScope("profile", ScopeType.PROFILE, registry.globalScope());
        var agentA = registry.createScope("a", ScopeType.AGENT, profile);
        var agentB = registry.createScope("b", ScopeType.AGENT, profile);

        registry.markDiscovered(agentA, "deferred");
        assertTrue(registry.isDiscovered(agentA, "deferred"));
        assertFalse(registry.isDiscovered(agentB, "deferred"));
        assertEquals(1, registry.getAllSchemas("anthropic", agentA).size());
        assertTrue(registry.getAllSchemas("anthropic", agentB).isEmpty());

        registration.close();
        registration.close();
        assertNull(registry.get(agentA, "deferred"));
    }

    private static Tool tool(String name, String output, boolean deferred) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public boolean shouldDefer() { return deferred; }
            public Map<String, Object> schema() {
                return Map.of("name", name, "description", "test", "input_schema", Map.of());
            }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success(output); }
        };
    }
}
