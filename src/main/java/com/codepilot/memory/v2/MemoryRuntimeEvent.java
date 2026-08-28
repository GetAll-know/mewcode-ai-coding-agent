package com.codepilot.memory.v2;

/** Low-sensitivity lifecycle signal; it never carries query or memory content. */
public record MemoryRuntimeEvent(long time, String sessionId, String phase,
                                 String status, String code) {
    public MemoryRuntimeEvent {
        sessionId = sessionId == null ? "" : sessionId;
        phase = phase == null ? "" : phase;
        status = status == null ? "" : status;
        code = code == null ? "" : code;
    }
}
