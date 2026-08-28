package com.codepilot.evolution.trajectory;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.List;

public final class TrajectorySource {
    public static final int DEFAULT_MAX_EVENTS = 10_000;
    private final int maxEvents;
    public record Selection(String sessionId, List<? extends SessionEvent> events, boolean lossy) { }

    public TrajectorySource() { this(DEFAULT_MAX_EVENTS); }
    public TrajectorySource(int maxEvents) {
        if (maxEvents < 1) throw new IllegalArgumentException("maxEvents must be positive");
        this.maxEvents = maxEvents;
    }

    public Selection select(String sessionId, List<? extends SessionEvent> events,
                            boolean allowLossy) {
        if (events == null || events.isEmpty()) throw new IllegalArgumentException("session has no events");
        if (events.size() > maxEvents)
            throw new IllegalStateException("trajectory exceeds event limit: " + events.size() + " > " + maxEvents);
        boolean ended = events.stream().anyMatch(event -> EventTypes.SESSION_ENDED.equals(event.type()));
        if (!ended) throw new IllegalStateException("session is not ended and cannot be distilled");
        boolean optedOut = events.stream().anyMatch(event -> EventTypes.CONTEXT_INJECTED.equals(event.type())
                && "evolution-opt-out".equals(event.data().path("source").asText()));
        if (optedOut) throw new IllegalStateException("session opted out of skill evolution");
        boolean lossy = events.stream().filter(event -> EventTypes.SESSION_STARTED.equals(event.type()))
                .anyMatch(event -> event.data().path("lossy").asBoolean(false));
        if (lossy && !allowLossy) throw new IllegalStateException("lossy session is excluded from automatic distillation");
        return new Selection(sessionId, List.copyOf(events), lossy);
    }
}
