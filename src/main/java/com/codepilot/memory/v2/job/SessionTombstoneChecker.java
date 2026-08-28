package com.codepilot.memory.v2.job;

@FunctionalInterface
public interface SessionTombstoneChecker {
    boolean isDeleted(String sessionId) throws Exception;

    static SessionTombstoneChecker none() {
        return sessionId -> false;
    }
}
