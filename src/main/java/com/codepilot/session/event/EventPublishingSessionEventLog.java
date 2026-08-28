package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.codepilot.runtime.plugin.RuntimeEventBus;

import java.util.List;

/** Decorator that exposes durable session facts to event-consuming plugins. */
public final class EventPublishingSessionEventLog implements SessionEventLog {
    private final SessionEventLog delegate;
    private final RuntimeEventBus bus;
    private boolean ended;
    public EventPublishingSessionEventLog(SessionEventLog delegate, RuntimeEventBus bus) {
        this.delegate = delegate; this.bus = bus;
        this.ended = delegate.events().stream().anyMatch(event -> EventTypes.SESSION_ENDED.equals(event.type()));
    }
    @Override public synchronized SessionEvent append(String type, boolean ignorable, JsonNode data)
            throws SessionEventValidationException, SessionPersistenceException {
        if (EventTypes.SESSION_ENDED.equals(type) && ended)
            throw new SessionEventValidationException("session already has a terminal event");
        SessionEvent event = delegate.append(type, ignorable, data);
        // The coordinator may start immediately; make the ended event and all prior
        // trajectory records visible on disk before publishing the runtime signal.
        if (EventTypes.SESSION_ENDED.equals(type)) { delegate.flush(); ended = true; }
        bus.publish(event);
        if (EventTypes.SESSION_ENDED.equals(type)) {
            bus.publish(new SessionEnded(event.sessionId(), data.path("reason").asText("unknown"), event.time()));
        }
        return event;
    }
    @Override public List<SessionEvent> events() { return delegate.events(); }
    @Override public String sessionId() { return delegate.sessionId(); }
    @Override public void flush() throws SessionPersistenceException { delegate.flush(); }
    @Override public void checkpoint() throws SessionPersistenceException { delegate.checkpoint(); }
    @Override public void close() throws SessionPersistenceException { delegate.close(); }
}
