package com.codepilot.runtime.spi;

import com.codepilot.session.event.SessionEventRecorder;

import java.util.Optional;

/**
 * Profile-scoped owner of session event logs. Implementations are thread-safe;
 * each session id has at most one open recorder and is closed by its owner.
 */
public interface SessionFactory extends AutoCloseable {
    SessionEventRecorder open(String sessionId, boolean recover) throws Exception;
    Optional<SessionEventRecorder> current(String sessionId);
    void close(String sessionId) throws Exception;
    @Override void close() throws Exception;
}
