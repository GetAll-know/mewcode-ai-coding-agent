package com.codepilot.tool.runtime;

@FunctionalInterface
public interface AroundToolInterceptor {
    ToolExecutionResult intercept(ToolExecution execution, Chain next) throws Exception;

    @FunctionalInterface
    interface Chain {
        ToolExecutionResult proceed(ToolExecution execution) throws Exception;
    }
}
