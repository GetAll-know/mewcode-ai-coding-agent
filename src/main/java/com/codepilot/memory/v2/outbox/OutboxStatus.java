package com.codepilot.memory.v2.outbox;

public enum OutboxStatus {
    PENDING,
    IN_FLIGHT,
    RETRY_WAIT,
    DELIVERED,
    SKIPPED,
    RETRACTED,
    DEAD_LETTER
}
