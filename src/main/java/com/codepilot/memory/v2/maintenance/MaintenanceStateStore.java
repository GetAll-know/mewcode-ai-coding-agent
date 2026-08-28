package com.codepilot.memory.v2.maintenance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.store.BoundedFileLock;
import com.codepilot.memory.v2.store.SecureStateDirectory;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Durable low-sensitivity checkpoints for maintenance runs. */
public final class MaintenanceStateStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path path;
    private final Path lockPath;
    private final Duration timeout;

    public MaintenanceStateStore(Path stateRoot) throws Exception {
        this(stateRoot, Duration.ofSeconds(5));
    }

    public MaintenanceStateStore(Path stateRoot, Duration timeout) throws Exception {
        directory = new SecureStateDirectory(Objects.requireNonNull(stateRoot, "stateRoot"));
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        path = directory.resolveFile("maintenance-state.jsonl");
        lockPath = directory.resolveFile("maintenance-state.lock");
    }

    public RunState begin(String runId, int plannedActions, Instant now) throws Exception {
        return update(runId, plannedActions, null, Status.RUNNING, FailureCode.NONE, now);
    }

    public RunState checkpoint(String runId, int plannedActions, int completedActions, Instant now) throws Exception {
        return update(runId, plannedActions, completedActions, Status.RUNNING, FailureCode.NONE, now);
    }

    public RunState complete(String runId, int plannedActions, Instant now) throws Exception {
        return update(runId, plannedActions, plannedActions, Status.COMPLETED, FailureCode.NONE, now);
    }

    public RunState fail(String runId, int plannedActions, int completedActions,
                         FailureCode failureCode, Instant now) throws Exception {
        if (failureCode == null || failureCode == FailureCode.NONE) {
            throw new IllegalArgumentException("failureCode is required for failed maintenance");
        }
        return update(runId, plannedActions, completedActions, Status.FAILED, failureCode, now);
    }

    public List<RunState> states() throws Exception {
        return BoundedFileLock.execute(lockPath, timeout, () -> List.copyOf(load().values()));
    }

    public RunState state(String runId) throws Exception {
        require(runId, "runId");
        return BoundedFileLock.execute(lockPath, timeout, () -> {
            RunState state = load().get(runId);
            if (state == null) throw new IllegalArgumentException("unknown maintenance run");
            return state;
        });
    }

    private RunState update(String runId, int plannedActions, Integer completedActions,
                            Status status, FailureCode failureCode, Instant now) throws Exception {
        require(runId, "runId");
        if (plannedActions < 0 || completedActions != null
                && (completedActions < 0 || completedActions > plannedActions)) {
            throw new IllegalArgumentException("invalid maintenance action counts");
        }
        Objects.requireNonNull(now, "now");
        return BoundedFileLock.execute(lockPath, timeout, () -> {
            LinkedHashMap<String, RunState> states = load();
            RunState previous = states.get(runId);
            if (previous != null && previous.plannedActions() != plannedActions) {
                throw new IllegalStateException("maintenance run plan changed");
            }
            int completed = completedActions == null
                    ? previous == null ? 0 : previous.completedActions() : completedActions;
            if (previous != null && completed < previous.completedActions()) {
                throw new IllegalStateException("maintenance progress cannot move backwards");
            }
            if (previous != null && previous.status() == Status.COMPLETED && status == Status.RUNNING) return previous;
            if (previous != null && previous.status() == status && previous.completedActions() == completed
                    && previous.failureCode() == failureCode) return previous;
            int attempts = previous == null ? 1 : previous.attempts();
            if (status == Status.RUNNING && previous != null && previous.status() == Status.FAILED) attempts++;
            Instant startedAt = previous == null ? now : previous.startedAt();
            RunState next = new RunState(runId, status, plannedActions, completed, attempts,
                    startedAt, now, failureCode);
            if (next.equals(previous)) return previous;
            append(next); return next;
        });
    }

    private LinkedHashMap<String, RunState> load() throws Exception {
        LinkedHashMap<String, RunState> states = new LinkedHashMap<>();
        if (!java.nio.file.Files.exists(path)) return states;
        directory.verifyContained(path);
        try {
            for (String line : java.nio.file.Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                JsonNode node = MAPPER.readTree(line);
                if (node.path("formatVersion").asInt() != 1) throw new IllegalStateException();
                RunState state = new RunState(node.path("runId").asText(), Status.valueOf(node.path("status").asText()),
                        node.path("plannedActions").asInt(), node.path("completedActions").asInt(),
                        node.path("attempts").asInt(), Instant.parse(node.path("startedAt").asText()),
                        Instant.parse(node.path("updatedAt").asText()), FailureCode.valueOf(node.path("failureCode").asText()));
                states.put(state.runId(), state);
            }
        } catch (Exception ignored) {
            throw new StateUnavailableException();
        }
        return states;
    }

    private void append(RunState state) throws Exception {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("formatVersion", 1); node.put("runId", state.runId()); node.put("status", state.status().name());
        node.put("plannedActions", state.plannedActions()); node.put("completedActions", state.completedActions());
        node.put("attempts", state.attempts()); node.put("startedAt", state.startedAt().toString());
        node.put("updatedAt", state.updatedAt().toString()); node.put("failureCode", state.failureCode().name());
        byte[] bytes = (MAPPER.writeValueAsString(node) + "\n").getBytes(StandardCharsets.UTF_8);
        directory.verifyContained(path);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        directory.secureFile(path);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        if (field.equals("runId") && !value.matches("[a-z][a-z0-9-]{1,31}-[0-9a-f]{32,64}")) {
            throw new IllegalArgumentException("runId must be an opaque maintenance identifier");
        }
    }

    public enum Status { RUNNING, COMPLETED, FAILED }
    public enum FailureCode { NONE, STALE_PLAN, STORE_UNAVAILABLE, INVALID_TRANSITION, INTERNAL }

    public static final class StateUnavailableException extends Exception {
        public StateUnavailableException() { super("maintenance state is unavailable"); }
    }

    public record RunState(String runId, Status status, int plannedActions, int completedActions,
                           int attempts, Instant startedAt, Instant updatedAt, FailureCode failureCode) {
        public RunState {
            require(runId, "runId");
            Objects.requireNonNull(status, "status"); Objects.requireNonNull(startedAt, "startedAt");
            Objects.requireNonNull(updatedAt, "updatedAt"); Objects.requireNonNull(failureCode, "failureCode");
            if (plannedActions < 0 || completedActions < 0 || completedActions > plannedActions || attempts <= 0) {
                throw new IllegalArgumentException("invalid maintenance state counters");
            }
        }
    }
}
