package com.codepilot.permission;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PermissionPolicyIntersectionTest {
    @TempDir Path project;

    @Test
    void bypassModeCannotOverrideHostDangerousCommandOrProjectSandbox() {
        var checker = new PermissionChecker(PermissionMode.BYPASS, project);

        assertEquals(PermissionMode.Decision.DENY,
                checker.check(tool("Bash", ToolCategory.COMMAND),
                        Map.of("command", "rm -rf /")).decision());
        assertEquals(PermissionMode.Decision.DENY,
                checker.check(tool("WriteFile", ToolCategory.WRITE),
                        Map.of("file_path", project.resolveSibling("outside.txt").toString())).decision());
    }

    @Test
    void durableDenyRuleOverridesSafeCommandShortcutAndPlanException() throws Exception {
        Path settings = project.resolve(".codepilot");
        Files.createDirectories(settings);
        Files.writeString(settings.resolve("permissions.yaml"), """
                - rule: "Bash(git *)"
                  effect: deny
                - rule: "WriteFile(**/plan.md)"
                  effect: deny
                """);
        var checker = new PermissionChecker(PermissionMode.PLAN, project);

        assertEquals(PermissionMode.Decision.DENY,
                checker.check(tool("Bash", ToolCategory.COMMAND),
                        Map.of("command", "git status")).decision());
        assertEquals(PermissionMode.Decision.DENY,
                checker.check(tool("WriteFile", ToolCategory.WRITE),
                        Map.of("file_path", project.resolve(".codepilot/plans/plan.md").toString())).decision());
    }

    private static Tool tool(String name, ToolCategory category) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return category; }
            public Map<String, Object> schema() { return Map.of(); }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("unused"); }
        };
    }
}
