package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Buffered append-only JSONL store backed by an authoritative in-memory log. */
public final class JsonlSessionStore implements SessionEventLog {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path path;
    private final InMemorySessionEventLog memory;
    private final BufferedWriter writer;
    private final Consumer<PersistenceStatus> statusObserver;
    private long persistedThroughSeq;
    private String failure = "";
    private boolean closed;

    public static JsonlSessionStore create(Path path, String sessionId)
            throws SessionPersistenceException, SessionEventValidationException {
        return open(path, sessionId, false, ignored -> { });
    }

    public static JsonlSessionStore create(
            Path path, String sessionId, Consumer<PersistenceStatus> statusObserver)
            throws SessionPersistenceException, SessionEventValidationException {
        return open(path, sessionId, false, statusObserver);
    }

    public static JsonlSessionStore recover(Path path, String sessionId)
            throws SessionPersistenceException, SessionEventValidationException {
        return open(path, sessionId, true, ignored -> { });
    }

    public static JsonlSessionStore recover(
            Path path, String sessionId, Consumer<PersistenceStatus> statusObserver)
            throws SessionPersistenceException, SessionEventValidationException {
        return open(path, sessionId, true, statusObserver);
    }

    private static JsonlSessionStore open(Path path, String sessionId, boolean recover,
                                          Consumer<PersistenceStatus> statusObserver)
            throws SessionPersistenceException, SessionEventValidationException {
        try {
            Path parent = path.toAbsolutePath().normalize().getParent();
            if (parent != null) Files.createDirectories(parent);
            List<SessionEvent> recovered = recover && Files.exists(path)
                    ? readEvents(path, sessionId) : List.of();
            BufferedWriter writer = recover
                    ? Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                    : Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return new JsonlSessionStore(path, sessionId, recovered, writer, statusObserver);
        } catch (SessionEventValidationException e) {
            throw e;
        } catch (IOException e) {
            throw new SessionPersistenceException(
                    "failed to open session event store: " + path, e, null);
        }
    }

    JsonlSessionStore(Path path, String sessionId,
                      List<SessionEvent> recovered, BufferedWriter writer,
                      Consumer<PersistenceStatus> statusObserver)
            throws SessionEventValidationException {
        this.path = path;
        this.memory = new InMemorySessionEventLog(sessionId);
        for (SessionEvent event : recovered) memory.appendRecovered(event);
        this.writer = writer;
        this.statusObserver = statusObserver == null ? ignored -> { } : statusObserver;
        this.persistedThroughSeq = recovered.size() - 1L;
    }

    @Override
    public synchronized SessionEvent append(String type, boolean ignorable, JsonNode data)
            throws SessionEventValidationException, SessionPersistenceException {
        ensureOpen();
        SessionEvent event = memory.append(type, ignorable, data);
        try {
            writer.write(MAPPER.writeValueAsString(event));
            writer.newLine();
            return event;
        } catch (IOException e) {
            failure = com.codepilot.security.SensitiveText.error(e);
            notifyStatus();
            throw new SessionPersistenceException(
                    "event committed in memory but failed to buffer at seq " + event.seq(), e, event);
        }
    }

    @Override
    public synchronized List<SessionEvent> events() {
        return memory.events();
    }

    @Override
    public String sessionId() {
        return memory.sessionId();
    }

    public Path path() { return path; }

    public synchronized PersistenceStatus status() {
        return new PersistenceStatus(failure.isEmpty(), persistedThroughSeq, failure);
    }

    @Override
    public synchronized void flush() throws SessionPersistenceException {
        ensureOpen();
        try {
            writer.flush();
            persistedThroughSeq = memory.events().size() - 1L;
            failure = "";
            notifyStatus();
        } catch (IOException e) {
            failure = com.codepilot.security.SensitiveText.error(e);
            notifyStatus();
            throw new SessionPersistenceException("failed to flush session event store", e, null);
        }
    }

    @Override
    public synchronized void close() throws SessionPersistenceException {
        if (closed) return;
        SessionPersistenceException failureToThrow = null;
        try {
            flush();
        } catch (SessionPersistenceException e) {
            failureToThrow = e;
        }
        try {
            writer.close();
        } catch (IOException e) {
            if (failureToThrow == null) {
                failureToThrow = new SessionPersistenceException(
                        "failed to close session event store", e, null);
            } else {
                failureToThrow.addSuppressed(e);
            }
        } finally {
            closed = true;
            memory.close();
        }
        if (failureToThrow != null) throw failureToThrow;
    }

    public static List<SessionEvent> readEvents(Path path, String expectedSessionId)
            throws IOException, SessionEventValidationException {
        byte[] bytes = Files.readAllBytes(path);
        ArrayList<SessionEvent> events = new ArrayList<>();
        int lineStart = 0;
        for (int index = 0; index <= bytes.length; index++) {
            boolean atEnd = index == bytes.length;
            if (!atEnd && bytes[index] != '\n') continue;
            boolean completeLine = !atEnd;
            int length = index - lineStart;
            if (length > 0 && bytes[lineStart + length - 1] == '\r') length--;
            if (length > 0) {
                String line = new String(bytes, lineStart, length, StandardCharsets.UTF_8);
                try {
                    SessionEventEnvelope event = MAPPER.readValue(line, SessionEventEnvelope.class);
                    SessionEventValidator.validate(event, expectedSessionId, events.size());
                    events.add(event);
                } catch (Exception failure) {
                    if (!completeLine && index == bytes.length) {
                        break; // crash-torn final line only
                    }
                    if (failure instanceof SessionEventValidationException validation) throw validation;
                    throw new SessionEventValidationException(
                            "invalid session event at line " + (events.size() + 1), failure);
                }
            }
            lineStart = index + 1;
        }
        return List.copyOf(events);
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("session event store is closed");
    }

    private void notifyStatus() {
        try {
            statusObserver.accept(status());
        } catch (RuntimeException ignored) {
            // Observability must not change persistence semantics.
        }
    }
}
