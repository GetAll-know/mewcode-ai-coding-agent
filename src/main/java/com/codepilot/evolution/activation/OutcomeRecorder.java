package com.codepilot.evolution.activation;

import java.util.Objects;

@FunctionalInterface
public interface OutcomeRecorder {
    void record(Outcome outcome);

    default String sessionId() { return "active-session"; }

    static OutcomeRecorder forSession(String sessionId, java.util.function.Consumer<Outcome> consumer) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(consumer, "consumer");
        return new OutcomeRecorder() {
            public void record(Outcome outcome) { consumer.accept(outcome); }
            public String sessionId() { return sessionId; }
        };
    }

    record Outcome(String sessionId, String skillName, String versionId, String route,
                   boolean success, String failureClass, long latencyMillis) {
        public Outcome {
            if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
            if (skillName == null || skillName.isBlank()) throw new IllegalArgumentException("skill name is required");
            if (versionId == null || versionId.isBlank()) throw new IllegalArgumentException("version id is required");
            route = stableIdentifier(route, "unknown");
            failureClass = stableIdentifier(failureClass, "unknown-failure");
            if (success) failureClass = "";
            if (latencyMillis < 0) throw new IllegalArgumentException("latency must be non-negative");
        }

        private static String stableIdentifier(String value, String fallback) {
            if (value == null || value.isBlank()) return fallback;
            return value.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*") ? value : fallback;
        }
    }

    static OutcomeRecorder rejectingNull() { return outcome -> Objects.requireNonNull(outcome, "outcome"); }
}
