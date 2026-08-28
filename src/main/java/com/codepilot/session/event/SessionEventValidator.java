package com.codepilot.session.event;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Enforces the append-only v1 envelope invariants during append and recovery. */
public final class SessionEventValidator {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SessionEventValidator() { }

    public static void validate(SessionEvent event, String expectedSessionId, long expectedSeq)
            throws SessionEventValidationException {
        if (event == null) throw new SessionEventValidationException("event is required");
        if (event.formatVersion() != SessionEvent.FORMAT_VERSION) {
            throw new SessionEventValidationException(
                    "unsupported format_version: " + event.formatVersion());
        }
        if (event.sessionId() == null || event.sessionId().isBlank()) {
            throw new SessionEventValidationException("session_id is required");
        }
        if (expectedSessionId != null && !expectedSessionId.equals(event.sessionId())) {
            throw new SessionEventValidationException("session_id changed at seq " + expectedSeq);
        }
        if (event.seq() != expectedSeq) {
            throw new SessionEventValidationException(
                    "expected seq " + expectedSeq + " but found " + event.seq());
        }
        if (event.time() <= 0) {
            throw new SessionEventValidationException("event time must be positive at seq " + expectedSeq);
        }
        if (event.type() == null || event.type().isBlank()) {
            throw new SessionEventValidationException("event type is required at seq " + expectedSeq);
        }
        if (!EventTypes.KNOWN.contains(event.type()) && !event.ignorable()) {
            throw new SessionEventValidationException(
                    "unknown required event type '" + event.type() + "' at seq " + expectedSeq);
        }
        if (event.data() == null) {
            throw new SessionEventValidationException("event data is required at seq " + expectedSeq);
        }
        try {
            MAPPER.writeValueAsBytes(event.data());
        } catch (Exception e) {
            throw new SessionEventValidationException(
                    "event data is not JSON serializable at seq " + expectedSeq, e);
        }
    }
}
