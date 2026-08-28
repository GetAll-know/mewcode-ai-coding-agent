package com.codepilot.memory.v2.extraction;

public record EvidenceEvent(long sequence, EvidenceAuthority authority) {
    public EvidenceEvent {
        if (sequence < 0) throw new IllegalArgumentException("sequence must be non-negative");
        if (authority == null) throw new IllegalArgumentException("authority is required");
    }
}
