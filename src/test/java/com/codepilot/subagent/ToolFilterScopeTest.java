package com.codepilot.subagent;

import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ToolFilterScopeTest {
    @Test
    void childFilterCannotRecoverToolDeniedByParentScope() {
        var registry = new ToolRegistry();
        registry.register(tool("ReadFile"));
        registry.register(tool("WriteFile"));
        var profile = registry.createScope("safe", ScopeType.PROFILE, registry.globalScope());
        var parent = registry.createScope("parent", ScopeType.AGENT, profile);
        registry.restrict(profile, Set.of("ReadFile"), Set.of());
        var childSpec = new SubAgentSpec("child", "test",
                List.of("ReadFile", "WriteFile"), List.of(), null, 1, null);

        ToolRegistry child = ToolFilter.filterForAgent(registry, parent, childSpec);

        assertNotNull(child.get("ReadFile"));
        assertNull(child.get("WriteFile"));
    }

    private static Tool tool(String name) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("ok"); }
        };
    }
}
