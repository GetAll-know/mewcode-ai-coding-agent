package com.codepilot.tool.runtime.adapter;

import com.codepilot.permission.PermissionChecker;
import com.codepilot.tool.runtime.ApprovalProvider;
import com.codepilot.tool.runtime.PreToolDecision;
import com.codepilot.tool.runtime.PreToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;

public final class PermissionPreInterceptor implements PreToolInterceptor {
    private final PermissionChecker checker;

    public PermissionPreInterceptor(PermissionChecker checker) { this.checker = checker; }

    @Override
    public PreToolDecision decide(ToolExecution execution) {
        var check = checker.check(execution.resolvedTool(), execution.arguments());
        return switch (check.decision()) {
            case ALLOW -> PreToolDecision.allow();
            case DENY -> PreToolDecision.deny("Permission denied: " + check.reason());
            case ASK -> PreToolDecision.ask(checker.describeToolAction(
                    execution.toolName(), execution.arguments()));
        };
    }

    @Override
    public void approvalResolved(ToolExecution execution, ApprovalProvider.Decision decision) {
        if (decision == ApprovalProvider.Decision.ALLOW_ALWAYS) {
            String content = extractContent(execution.toolName(), execution.arguments());
            if (content != null) checker.addAllowAlwaysRule(execution.toolName(), content);
        }
    }

    private static String extractContent(String toolName, java.util.Map<String, Object> args) {
        String field = switch (toolName) {
            case "Bash" -> "command";
            case "ReadFile", "WriteFile", "EditFile" -> "file_path";
            case "Glob", "Grep" -> "pattern";
            default -> null;
        };
        Object value = field == null ? null : args.get(field);
        return value instanceof String string ? string : null;
    }
}
