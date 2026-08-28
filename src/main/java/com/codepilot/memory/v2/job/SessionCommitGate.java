package com.codepilot.memory.v2.job;

/**
 * Runs a memory append while the target-scope write lock is held, after a second
 * session tombstone check. Implementations supply the durable governance commit sequence.
 */
@FunctionalInterface
public interface SessionCommitGate {
    long commitIfActive(String sessionId, MemoryAppend append) throws Exception;

    @FunctionalInterface
    interface MemoryAppend {
        void append(long commitSequence) throws Exception;
    }
}
