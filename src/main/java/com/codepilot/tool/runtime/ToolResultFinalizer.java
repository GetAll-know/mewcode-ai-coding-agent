package com.codepilot.tool.runtime;

@FunctionalInterface
public interface ToolResultFinalizer {
    ToolExecutionResult finalizeResult(ToolExecution execution, ToolExecutionResult result) throws Exception;
}
