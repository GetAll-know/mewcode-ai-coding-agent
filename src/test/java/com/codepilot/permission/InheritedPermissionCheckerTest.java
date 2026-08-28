package com.codepilot.permission;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InheritedPermissionCheckerTest {
    @TempDir Path project;

    @Test
    void childPreservesAllowsAndDeniesWhileTighteningInteractiveDecisions() {
        var parent = new PermissionChecker(PermissionMode.DEFAULT, project);
        var child = new InheritedPermissionChecker(parent);

        assertEquals(PermissionMode.Decision.ALLOW,
                child.check(tool("ReadProbe", ToolCategory.READ), Map.of()).decision());
        assertEquals(PermissionMode.Decision.ASK,
                parent.check(tool("CommandProbe", ToolCategory.COMMAND), Map.of()).decision());
        assertEquals(PermissionMode.Decision.DENY,
                child.check(tool("CommandProbe", ToolCategory.COMMAND), Map.of()).decision());
        child.addAllowAlwaysRule("CommandProbe", "");
        assertEquals(PermissionMode.Decision.ASK,
                parent.check(tool("CommandProbe", ToolCategory.COMMAND), Map.of()).decision());
        child.setMode(PermissionMode.BYPASS);
        assertEquals(PermissionMode.DEFAULT, parent.getMode());
        assertEquals(PermissionMode.Decision.DENY,
                child.check(tool("CommandProbe", ToolCategory.COMMAND), Map.of()).decision());
    }

    @Test
    void childCannotBypassParentHostSafetyDenial() {
        var parent = new PermissionChecker(PermissionMode.BYPASS, project);
        var child = new InheritedPermissionChecker(parent);

        assertEquals(PermissionMode.Decision.DENY,
                child.check(tool("Bash", ToolCategory.COMMAND),
                        Map.of("command", "rm -rf /")).decision());
    }

    private static Tool tool(String name, ToolCategory category) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return category; }
            public Map<String, Object> schema() { return Map.of(); }
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("unused");
            }
        };
    }
}
