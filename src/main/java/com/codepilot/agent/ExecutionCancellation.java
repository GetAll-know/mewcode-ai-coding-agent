package com.codepilot.agent;

import java.util.concurrent.atomic.AtomicBoolean;

/** Cooperative cancellation shared by an agent loop and its tool executor. */
public final class ExecutionCancellation implements com.codepilot.tool.runtime.CancellationToken {
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public boolean cancel() {
        return cancelled.compareAndSet(false, true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }
}
