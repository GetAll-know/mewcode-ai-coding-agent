package com.codepilot.memory.v2.outbox;

@FunctionalInterface
public interface OutboxEnqueueGuard {
    boolean canEnqueue() throws Exception;

    static OutboxEnqueueGuard always() {
        return () -> true;
    }
}
