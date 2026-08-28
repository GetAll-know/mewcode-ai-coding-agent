package com.codepilot.tool.runtime;

@FunctionalInterface
public interface ToolResultObserver {
    void observe(ToolExecution execution, ToolExecutionResult result) throws Exception;
}
