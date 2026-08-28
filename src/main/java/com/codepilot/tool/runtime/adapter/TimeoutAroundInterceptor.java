package com.codepilot.tool.runtime.adapter;

import com.codepilot.tool.runtime.AroundToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolExecutionStatus;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

public final class TimeoutAroundInterceptor implements AroundToolInterceptor {
    private final Function<String, Duration> timeoutFor;

    public TimeoutAroundInterceptor(Function<String, Duration> timeoutFor) {
        this.timeoutFor = timeoutFor;
    }

    @Override
    public ToolExecutionResult intercept(ToolExecution execution, Chain next) {
        if (execution.cancellationToken().isCancelled()) return cancelled(execution);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            var future = executor.submit(() -> next.proceed(execution));
            try {
                ToolExecutionResult result = future.get(
                        timeoutFor.apply(execution.toolName()).toNanos(), TimeUnit.NANOSECONDS);
                return execution.cancellationToken().isCancelled() ? cancelled(execution) : result;
            } catch (TimeoutException e) {
                future.cancel(true);
                return new ToolExecutionResult(execution.executionId(), execution.callId(),
                        execution.toolName(), "Tool '" + execution.toolName() + "' timed out after "
                        + timeoutFor.apply(execution.toolName()).toMillis() + " ms", true,
                        ToolExecutionStatus.TIMEOUT, 0);
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                return cancelled(execution);
            } catch (ExecutionException e) {
                String message = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
                return new ToolExecutionResult(execution.executionId(), execution.callId(),
                        execution.toolName(), "Tool executor failure: " + message, true,
                        ToolExecutionStatus.ERROR, 0);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static ToolExecutionResult cancelled(ToolExecution execution) {
        return new ToolExecutionResult(execution.executionId(), execution.callId(),
                execution.toolName(), "Tool execution cancelled", true,
                ToolExecutionStatus.CANCELLED, 0);
    }
}
