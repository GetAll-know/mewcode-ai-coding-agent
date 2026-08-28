package com.codepilot.session.event;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionEventLogTest {

    @TempDir
    Path tempDir;

    @Test
    void memoryLogAssignsContinuousSequenceAndRejectsUnknownRequiredEvents() throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(1_780_000_000_000L), ZoneOffset.UTC);
        InMemorySessionEventLog log = new InMemorySessionEventLog("session-a", clock);

        SessionEvent first = log.append(EventTypes.SESSION_STARTED, false,
                EventData.of(new SessionHeader(1, tempDir.toString(), clock.millis(), "", null, false)));
        SessionEvent second = log.append("extension/observed", true, EventData.empty());

        assertEquals(0, first.seq());
        assertEquals(1, second.seq());
        assertEquals(clock.millis(), first.time());
        assertThrows(SessionEventValidationException.class,
                () -> log.append("extension/required", false, EventData.empty()));
        assertEquals(2, log.events().size());
    }

    @Test
    void jsonlStoreFlushesAndRecoversExactEvents() throws Exception {
        Path file = tempDir.resolve("s.events.jsonl");
        try (JsonlSessionStore store = JsonlSessionStore.create(file, "s")) {
            store.append(EventTypes.USER_MESSAGE, false,
                    EventData.map(Map.of("content", "hello")));
            store.append(EventTypes.ASSISTANT_MESSAGE, false,
                    EventData.map(Map.of("content", "world")));
            assertEquals(-1, store.status().persistedThroughSeq());
            store.checkpoint();
            assertEquals(1, store.status().persistedThroughSeq());
        }

        try (JsonlSessionStore recovered = JsonlSessionStore.recover(file, "s")) {
            assertEquals(2, recovered.events().size());
            assertEquals("hello", recovered.events().getFirst().data().path("content").asText());
            assertEquals(EventTypes.ASSISTANT_MESSAGE, recovered.events().getLast().type());
        }
        assertThrows(SessionPersistenceException.class,
                () -> JsonlSessionStore.create(file, "s"));
    }

    @Test
    void recoveryIgnoresOnlyCrashTornFinalLine() throws Exception {
        Path file = tempDir.resolve("tail.events.jsonl");
        try (JsonlSessionStore store = JsonlSessionStore.create(file, "tail")) {
            store.append(EventTypes.USER_MESSAGE, false, EventData.map(Map.of("content", "safe")));
        }
        Files.writeString(file, "{\"format_version\":1", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);

        assertEquals(1, JsonlSessionStore.readEvents(file, "tail").size());
    }

    @Test
    void recoveryFailsLoudlyOnMiddleCorruptionAndSequenceGap() throws Exception {
        Path corrupt = tempDir.resolve("middle.events.jsonl");
        Files.writeString(corrupt, "not-json\n{}\n", StandardCharsets.UTF_8);
        assertThrows(SessionEventValidationException.class,
                () -> JsonlSessionStore.readEvents(corrupt, "s"));

        Path gap = tempDir.resolve("gap.events.jsonl");
        SessionEventEnvelope event = new SessionEventEnvelope(1, "s", 3,
                System.currentTimeMillis(), EventTypes.USER_MESSAGE, false,
                EventData.map(Map.of("content", "gap")));
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(event) + "\n";
        Files.writeString(gap, json, StandardCharsets.UTF_8);
        SessionEventValidationException failure = assertThrows(SessionEventValidationException.class,
                () -> JsonlSessionStore.readEvents(gap, "s"));
        assertTrue(failure.getMessage().contains("expected seq 0"));
    }

    @Test
    void persistenceFailureReturnsExplicitStatusAndNotifiesObserver() throws Exception {
        List<PersistenceStatus> observed = new ArrayList<>();
        Writer failingWriter = new Writer() {
            @Override public void write(char[] cbuf, int off, int len) { }
            @Override public void flush() throws IOException { throw new IOException("disk unavailable"); }
            @Override public void close() { }
        };
        JsonlSessionStore store = new JsonlSessionStore(tempDir.resolve("failure.events.jsonl"),
                "failure", List.of(), new BufferedWriter(failingWriter), observed::add);
        store.append(EventTypes.USER_MESSAGE, false, EventData.map(Map.of("content", "committed")));

        SessionPersistenceException failure = assertThrows(
                SessionPersistenceException.class, store::flush);

        assertTrue(failure.getMessage().contains("flush"));
        assertEquals(1, store.events().size());
        assertFalse(store.status().healthy());
        assertEquals("disk unavailable", store.status().failure());
        assertTrue(observed.stream().anyMatch(status -> !status.healthy()));
        assertThrows(SessionPersistenceException.class, store::close);
    }
}
