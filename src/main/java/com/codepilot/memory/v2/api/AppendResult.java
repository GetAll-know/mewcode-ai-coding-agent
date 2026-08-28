package com.codepilot.memory.v2.api;

public record AppendResult(long sequence, String eventId, boolean duplicate) {
    public AppendResult {
        if (sequence <= 0) throw new IllegalArgumentException("sequence must be positive");
        if (eventId == null || eventId.isBlank()) throw new IllegalArgumentException("eventId is required");
    }
}
