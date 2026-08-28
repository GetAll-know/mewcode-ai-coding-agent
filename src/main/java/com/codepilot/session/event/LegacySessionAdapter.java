package com.codepilot.session.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.session.SessionManager;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only, explicitly lossy conversion of legacy role/content JSONL sessions. */
public final class LegacySessionAdapter {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LegacySessionAdapter() { }

    public static List<SessionEvent> read(String workDir, String sessionId)
            throws SessionEventValidationException {
        List<SessionManager.SessionMessage> messages = SessionManager.loadSession(workDir, sessionId);
        long createdAt = messages.isEmpty() || messages.getFirst().timestamp() <= 0
                ? Instant.now().toEpochMilli()
                : messages.getFirst().timestamp() * 1_000L;
        List<SessionEvent> events = new ArrayList<>();
        SessionHeader header = new SessionHeader(1, Path.of(workDir).toAbsolutePath().normalize().toString(),
                createdAt, "", null, true);
        append(events, sessionId, createdAt, EventTypes.SESSION_STARTED,
                EventData.map(Map.of("header", EventData.of(header), "lossy", true)));

        for (SessionManager.SessionMessage message : messages) {
            long time = message.timestamp() > 0 ? message.timestamp() * 1_000L : createdAt;
            if (message.isCompactBoundary()) {
                try {
                    SessionManager.CompactBoundary boundary = MAPPER.readValue(
                            message.content(), SessionManager.CompactBoundary.class);
                    List<Map<String, String>> keep = boundary.keep().stream()
                            .map(item -> Map.of("role", item.role(), "content", item.content()))
                            .toList();
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("summary", boundary.summary());
                    data.put("keep", keep);
                    data.put("legacy", true);
                    append(events, sessionId, time, EventTypes.COMPACTION_SUMMARY, EventData.map(data));
                } catch (Exception ignored) {
                    // Match the legacy reader: a corrupt boundary does not invent replacement state.
                }
                continue;
            }
            String type = "assistant".equals(message.role())
                    ? EventTypes.ASSISTANT_MESSAGE : EventTypes.USER_MESSAGE;
            append(events, sessionId, time, type,
                    EventData.map(Map.of("content", message.content(), "legacy", true)));
        }
        return List.copyOf(events);
    }

    private static void append(List<SessionEvent> events, String sessionId, long time,
                               String type, com.fasterxml.jackson.databind.JsonNode data)
            throws SessionEventValidationException {
        SessionEvent event = new SessionEventEnvelope(1, sessionId, events.size(),
                Math.max(1, time), type, false, data);
        SessionEventValidator.validate(event, sessionId, events.size());
        events.add(event);
    }
}
