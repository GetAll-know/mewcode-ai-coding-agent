package com.codepilot.tool.runtime;

import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.tool.Tool;

import java.util.Map;

public record ToolExecution(
        ToolExecutionId executionId,
        String callId,
        String rootCallId,
        String toolName,
        Map<String, Object> arguments,
        String agentId,
        ServiceScope scope,
        CancellationToken cancellationToken,
        Tool resolvedTool
) {
    public ToolExecution {
        if (executionId == null) throw new IllegalArgumentException("executionId is required");
        if (callId == null || callId.isBlank()) throw new IllegalArgumentException("callId is required");
        rootCallId = rootCallId == null || rootCallId.isBlank() ? callId : rootCallId;
        if (toolName == null || toolName.isBlank()) throw new IllegalArgumentException("toolName is required");
        arguments = arguments == null ? Map.of() : arguments;
        agentId = agentId == null ? "" : agentId;
        if (scope == null) throw new IllegalArgumentException("scope is required");
        if (cancellationToken == null) throw new IllegalArgumentException("cancellationToken is required");
        if (resolvedTool == null) throw new IllegalArgumentException("resolvedTool is required");
        if (!resolvedTool.name().equals(toolName)) {
            throw new IllegalArgumentException("resolved tool name mismatch");
        }
    }
}
