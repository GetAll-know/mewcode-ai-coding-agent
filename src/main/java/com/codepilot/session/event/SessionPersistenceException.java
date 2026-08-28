package com.codepilot.session.event;

public class SessionPersistenceException extends Exception {
    private final SessionEvent committedEvent;

    public SessionPersistenceException(String message, Throwable cause, SessionEvent committedEvent) {
        super(message, cause);
        this.committedEvent = committedEvent;
    }

    /** Non-null when the event reached the in-memory fact log before disk persistence failed. */
    public SessionEvent committedEvent() {
        return committedEvent;
    }
}
