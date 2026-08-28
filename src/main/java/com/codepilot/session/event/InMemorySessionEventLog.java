package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class InMemorySessionEventLog implements SessionEventLog {
    private final String sessionId;
    private final Clock clock;
    private final List<SessionEvent> events = new ArrayList<>();
    private boolean closed;

    public InMemorySessionEventLog(String sessionId) {
        this(sessionId, Clock.systemUTC());
    }

    public InMemorySessionEventLog(String sessionId, Clock clock) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId is required");
        }
        this.sessionId = sessionId;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized SessionEvent append(String type, boolean ignorable, JsonNode data)
            throws SessionEventValidationException {
        ensureOpen();
        SessionEvent event = new SessionEventEnvelope(
                SessionEvent.FORMAT_VERSION, sessionId, events.size(),
                clock.millis(), type, ignorable, data);
        appendRecovered(event);
        return event;
    }

    synchronized void appendRecovered(SessionEvent event) throws SessionEventValidationException {
        ensureOpen();
        SessionEventValidator.validate(event, sessionId, events.size());
        events.add(event);
    }

    @Override
    public synchronized List<SessionEvent> events() {
        return List.copyOf(events);
    }

    @Override
    public String sessionId() {
        return sessionId;
    }

    @Override
    public void flush() { }

    @Override
    public synchronized void close() {
        closed = true;
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("session event log is closed");
    }
}
