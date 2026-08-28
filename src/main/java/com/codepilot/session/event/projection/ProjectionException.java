package com.codepilot.session.event.projection;

public class ProjectionException extends Exception {
    public ProjectionException(String message) { super(message); }
    public ProjectionException(String message, Throwable cause) { super(message, cause); }
}
