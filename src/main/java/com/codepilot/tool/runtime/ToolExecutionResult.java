package com.codepilot.tool.runtime;

public record ToolExecutionResult(
        ToolExecutionId executionId,
        String callId,
        String toolName,
        String output,
        boolean error,
        ToolExecutionStatus status,
        long executionNanos
) {
    public ToolExecutionResult {
        output = output == null ? "" : output;
        if (executionId == null) throw new IllegalArgumentException("executionId is required");
        if (status == null) throw new IllegalArgumentException("status is required");
    }

    public ToolExecutionResult withOutput(String value) {
        return new ToolExecutionResult(executionId, callId, toolName, value,
                error, status, executionNanos);
    }

    public ToolExecutionResult withExecutionNanos(long value) {
        return new ToolExecutionResult(executionId, callId, toolName, output,
                error, status, value);
    }

    public static ToolExecutionResult denied(ToolExecution execution, String reason) {
        return new ToolExecutionResult(execution.executionId(), execution.callId(),
                execution.toolName(), reason, true, ToolExecutionStatus.DENIED, 0);
    }
}
