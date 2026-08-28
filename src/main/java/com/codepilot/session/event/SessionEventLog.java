package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public interface SessionEventLog extends AutoCloseable {
    SessionEvent append(String type, boolean ignorable, JsonNode data)
            throws SessionEventValidationException, SessionPersistenceException;

    List<SessionEvent> events();

    String sessionId();

    void flush() throws SessionPersistenceException;

    default void checkpoint() throws SessionPersistenceException {
        flush();
    }

    @Override
    void close() throws SessionPersistenceException;
}
