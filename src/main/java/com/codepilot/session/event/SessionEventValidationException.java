package com.codepilot.session.event;

public class SessionEventValidationException extends Exception {
    public SessionEventValidationException(String message) {
        super(message);
    }

    public SessionEventValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
