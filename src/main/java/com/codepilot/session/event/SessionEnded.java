package com.codepilot.session.event;

/** Stable runtime projection of the durable session/ended event. */
public record SessionEnded(String sessionId, String reason, long time) {
    public SessionEnded {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
        reason = reason == null || reason.isBlank() ? "unknown" : reason;
        if (time <= 0) time = System.currentTimeMillis();
    }
}
