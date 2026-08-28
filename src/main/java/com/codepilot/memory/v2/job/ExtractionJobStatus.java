package com.codepilot.memory.v2.job;

public enum ExtractionJobStatus {
    PENDING,
    RUNNING,
    RETRY_WAIT,
    SUCCEEDED,
    SKIPPED,
    CANCELLED,
    DEAD_LETTER
}
