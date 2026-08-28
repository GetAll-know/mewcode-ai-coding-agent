package com.codepilot.tool.runtime.adapter;

import com.codepilot.tool.runtime.AroundToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolExecutionStatus;

import java.util.Set;

public final class RetryAroundInterceptor implements AroundToolInterceptor {
    private final int maxAttempts;
    private final Set<ToolExecutionStatus> retryable;

    public RetryAroundInterceptor(int maxAttempts, Set<ToolExecutionStatus> retryable) {
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryable = retryable == null ? Set.of() : Set.copyOf(retryable);
    }

    @Override
    public ToolExecutionResult intercept(ToolExecution execution, Chain next) throws Exception {
        ToolExecutionResult result = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (execution.cancellationToken().isCancelled()) break;
            result = next.proceed(execution);
            if (!retryable.contains(result.status())) return result;
        }
        return result == null ? new ToolExecutionResult(execution.executionId(), execution.callId(),
                execution.toolName(), "Tool execution cancelled", true,
                ToolExecutionStatus.CANCELLED, 0) : result;
    }
}
