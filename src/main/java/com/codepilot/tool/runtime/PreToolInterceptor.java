package com.codepilot.tool.runtime;

@FunctionalInterface
public interface PreToolInterceptor {
    PreToolDecision decide(ToolExecution execution) throws Exception;

    default void approvalResolved(ToolExecution execution, ApprovalProvider.Decision decision)
            throws Exception { }
}
