package com.codepilot.memory.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.evolution.trajectory.TrajectorySanitizer;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.memory.v2.extraction.EvidenceAuthority;
import com.codepilot.memory.v2.extraction.SanitizedTrajectory;
import com.codepilot.memory.v2.job.ExtractionJob;
import com.codepilot.memory.v2.job.SanitizedTrajectoryLoader;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEventRepository;

import java.util.LinkedHashMap;

/** Loads the canonical Session truth source and recursively redacts it before extraction. */
public final class SessionTrajectoryLoader implements SanitizedTrajectoryLoader {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final String workDir;
    private final int maxEvents;

    public SessionTrajectoryLoader(String workDir) { this(workDir, TrajectorySource.DEFAULT_MAX_EVENTS); }
    public SessionTrajectoryLoader(String workDir, int maxEvents) {
        this.workDir = java.util.Objects.requireNonNull(workDir, "workDir");
        if (maxEvents <= 0) throw new IllegalArgumentException("maxEvents must be positive");
        this.maxEvents = maxEvents;
    }

    @Override public SanitizedTrajectory load(ExtractionJob job) throws Exception {
        var events = SessionEventRepository.read(workDir, job.sessionId());
        var selected = new TrajectorySource(maxEvents).select(job.sessionId(), events, false);
        var sanitized = new TrajectorySanitizer().sanitize(selected, new SecretRedactor());
        ArrayNode content = MAPPER.createArrayNode();
        var authorities = new LinkedHashMap<Long, EvidenceAuthority>();
        for (var event : sanitized.trajectory().events()) {
            ObjectNode value = content.addObject();
            value.put("sequence", event.seq());
            value.put("type", event.type());
            value.set("data", event.data());
            authorities.put(event.seq(), authority(event.type()));
        }
        return new SanitizedTrajectory(job.sessionId(), content, authorities, sanitized.ruleVersion());
    }

    private static EvidenceAuthority authority(String type) {
        if (EventTypes.USER_MESSAGE.equals(type)) return EvidenceAuthority.USER;
        if (EventTypes.ASSISTANT_MESSAGE.equals(type) || EventTypes.ASSISTANT_CHUNK.equals(type)) {
            return EvidenceAuthority.ASSISTANT;
        }
        if (EventTypes.TOOL_CALL.equals(type) || EventTypes.TOOL_RESULT.equals(type)) {
            return EvidenceAuthority.TOOL;
        }
        return EvidenceAuthority.SYSTEM;
    }
}
