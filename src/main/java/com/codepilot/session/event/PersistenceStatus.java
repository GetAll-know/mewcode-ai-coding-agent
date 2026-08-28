package com.codepilot.session.event;

public record PersistenceStatus(boolean healthy, long persistedThroughSeq, String failure) {
    public PersistenceStatus {
        failure = failure == null ? "" : failure;
    }
}
