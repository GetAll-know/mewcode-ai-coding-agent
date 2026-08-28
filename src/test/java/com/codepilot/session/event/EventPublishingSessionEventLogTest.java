package com.codepilot.session.event;

import com.codepilot.runtime.plugin.RuntimeEventBus;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventPublishingSessionEventLogTest {
    @Test
    void allTerminalReasonsFlushBeforeOneStableRuntimeSignalAndDuplicateIsRejected() throws Exception {
        var cases = java.util.Map.of(
                "completed", "completed",
                "user cancelled", "cancelled",
                "request timeout", "timeout",
                "failed with error", "failed");
        for (var entry : cases.entrySet()) {
            var order = new ArrayList<String>();
            var delegate = new RecordingLog("session-" + entry.getValue(), order);
            var bus = new RuntimeEventBus();
            var endedSignals = new ArrayList<SessionEnded>();
            bus.subscribe(SessionEnded.class, signal -> {
                assertTrue(delegate.flushed);
                order.add("signal");
                endedSignals.add(signal);
            });
            var log = new EventPublishingSessionEventLog(delegate, bus);
            var recorder = new SessionEventRecorder(log);

            SessionEvent terminal = recorder.sessionEnded(entry.getKey());

            assertEquals(EventTypes.SESSION_ENDED, terminal.type());
            assertEquals(entry.getValue(), terminal.data().path("status").asText());
            assertEquals(List.of("append", "flush", "signal"), order);
            assertEquals(1, endedSignals.size());
            assertThrows(SessionEventValidationException.class,
                    () -> recorder.sessionEnded(entry.getKey()));
            assertEquals(1, delegate.events().size());
        }
    }

    private static final class RecordingLog implements SessionEventLog {
        private final InMemorySessionEventLog delegate;
        private final List<String> order;
        private boolean flushed;
        private RecordingLog(String sessionId, List<String> order) {
            this.delegate = new InMemorySessionEventLog(sessionId);
            this.order = order;
        }
        public SessionEvent append(String type, boolean ignorable, com.fasterxml.jackson.databind.JsonNode data)
                throws SessionEventValidationException {
            order.add("append"); return delegate.append(type, ignorable, data);
        }
        public List<SessionEvent> events() { return delegate.events(); }
        public String sessionId() { return delegate.sessionId(); }
        public void flush() { flushed = true; order.add("flush"); }
        public void close() { delegate.close(); }
    }
}
