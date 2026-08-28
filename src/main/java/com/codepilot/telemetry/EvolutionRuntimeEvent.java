package com.codepilot.telemetry;

public record EvolutionRuntimeEvent(long time, String profileId, String agentId,
                                    String sessionId, String jobId, String versionId,
                                    String phase, String status, String detail) {
    public EvolutionRuntimeEvent {
        profileId = safe(profileId);
        agentId = safe(agentId);
        sessionId = safe(sessionId);
        jobId = safe(jobId);
        versionId = safe(versionId);
        phase = safe(phase);
        status = safe(status);
        detail = com.codepilot.security.SensitiveText.limited(detail);
    }

    public EvolutionRuntimeEvent(long time, String sessionId, String phase,
                                 String status, String detail) {
        this(time, "", "", sessionId, "", "", phase, status, detail);
    }

    private static String safe(String value) { return value == null ? "" : value; }
}
