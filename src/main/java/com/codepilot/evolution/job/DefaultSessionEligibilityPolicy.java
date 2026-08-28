package com.codepilot.evolution.job;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.List;

/** Stable, local eligibility gates applied before durable work is processed. */
public final class DefaultSessionEligibilityPolicy implements SessionEligibilityPolicy {
    private final boolean allowLossy;
    private final int maxEvents;

    public DefaultSessionEligibilityPolicy(boolean allowLossy) { this(allowLossy, 10_000); }
    public DefaultSessionEligibilityPolicy(boolean allowLossy, int maxEvents) {
        if (maxEvents < 1) throw new IllegalArgumentException("maxEvents must be positive");
        this.allowLossy = allowLossy;
        this.maxEvents = maxEvents;
    }

    @Override public Decision evaluate(String sessionId, List<? extends SessionEvent> events) {
        if (events == null || events.isEmpty()) return Decision.skip("missing-session-events");
        if (events.size() > maxEvents) return Decision.skip("trajectory-event-limit-exceeded");
        if (events.stream().noneMatch(event -> EventTypes.SESSION_ENDED.equals(event.type())))
            return Decision.skip("session-not-ended");
        if (events.stream().anyMatch(event -> EventTypes.CONTEXT_INJECTED.equals(event.type())
                && "evolution-opt-out".equals(event.data().path("source").asText())))
            return Decision.skip("session-opted-out");
        boolean lossy = events.stream().filter(event -> EventTypes.SESSION_STARTED.equals(event.type()))
                .anyMatch(event -> event.data().path("lossy").asBoolean(false)
                        || event.data().path("header").path("lossy").asBoolean(false));
        if (lossy && !allowLossy) return Decision.skip("lossy-session");
        long substantive = events.stream().filter(DefaultSessionEligibilityPolicy::substantive).count();
        if (substantive < 2) return Decision.skip("trajectory-too-short");
        boolean effective = events.stream().anyMatch(event ->
                EventTypes.ASSISTANT_MESSAGE.equals(event.type())
                        && !event.data().path("content").asText().isBlank()
                || EventTypes.TOOL_RESULT.equals(event.type())
                        && !event.data().path("is_error").asBoolean()
                        && !event.data().path("output").asText().isBlank()
                || EventTypes.TURN_ENDED.equals(event.type())
                        && "completed".equalsIgnoreCase(event.data().path("status").asText()));
        return effective ? Decision.accepted() : Decision.skip("no-effective-result");
    }

    private static boolean substantive(SessionEvent event) {
        return EventTypes.USER_MESSAGE.equals(event.type())
                || EventTypes.ASSISTANT_MESSAGE.equals(event.type())
                || EventTypes.TOOL_CALL.equals(event.type())
                || EventTypes.TOOL_RESULT.equals(event.type());
    }
}
