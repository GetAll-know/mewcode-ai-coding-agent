package com.codepilot.memory.v2.api;

@FunctionalInterface
public interface WorkingMemoryReader {
    WorkingMemorySnapshot snapshot(String sessionId, String turnId) throws Exception;

    static WorkingMemoryReader empty() { return (sessionId, turnId) -> WorkingMemorySnapshot.empty(); }
}
