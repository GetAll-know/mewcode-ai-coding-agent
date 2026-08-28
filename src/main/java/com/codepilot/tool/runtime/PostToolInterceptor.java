package com.codepilot.tool.runtime;

@FunctionalInterface
public interface PostToolInterceptor {
    ToolExecutionResult apply(ToolExecution execution, ToolExecutionResult result) throws Exception;
}
