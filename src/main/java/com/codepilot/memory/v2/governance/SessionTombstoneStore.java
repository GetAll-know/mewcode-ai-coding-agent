package com.codepilot.memory.v2.governance;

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
import java.util.*;

/** Durable, append-only Session deletion markers. */
public final class SessionTombstoneStore implements com.codepilot.memory.v2.store.DeletedSessionSource {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path path;
    private final Path lockPath;
    private final Duration lockTimeout;

    public SessionTombstoneStore(Path stateRoot) throws Exception {
        this(stateRoot, Duration.ofSeconds(5));
    }

    public SessionTombstoneStore(Path stateRoot, Duration lockTimeout) throws Exception {
        directory = new SecureStateDirectory(stateRoot);
        path = directory.resolveFile("tombstones.jsonl");
        lockPath = directory.resolveFile("tombstones.lock");
        this.lockTimeout = Objects.requireNonNull(lockTimeout, "lockTimeout");
        BoundedFileLock.execute(lockPath, lockTimeout, () -> { load(); return null; });
    }

    public Tombstone markDeleted(String sessionId, String actor, String reason, long commitSequence) throws Exception {
        require(sessionId, "sessionId"); require(actor, "actor"); require(reason, "reason");
        if (sessionId.length() > 512 || actor.length() > 256 || reason.length() > 1024) {
            throw new IllegalArgumentException("tombstone field exceeds storage bound");
        }
        if (commitSequence < 0) throw new IllegalArgumentException("commitSequence must be non-negative");
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            Map<String, Tombstone> current = load();
            Tombstone duplicate = current.get(sessionId); if (duplicate != null) return duplicate;
            String safeActor = com.codepilot.security.SensitiveText.redact(actor).text();
            String safeReason = com.codepilot.security.SensitiveText.redact(reason).text();
            Tombstone value = new Tombstone(UUID.randomUUID().toString(), sessionId, Instant.now(), safeActor, safeReason, commitSequence);
            append(value); return value;
        });
    }

    public boolean contains(String sessionId) throws Exception {
        require(sessionId, "sessionId");
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> load().containsKey(sessionId));
    }

    public Optional<Tombstone> find(String sessionId) throws Exception {
        require(sessionId, "sessionId");
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> Optional.ofNullable(load().get(sessionId)));
    }

    public List<Tombstone> all() throws Exception {
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> List.copyOf(load().values()));
    }

    @Override public Set<String> deletedSessionIds() throws Exception {
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> Set.copyOf(load().keySet()));
    }

    private Map<String, Tombstone> load() throws Exception {
        LinkedHashMap<String, Tombstone> values = new LinkedHashMap<>();
        if (!java.nio.file.Files.exists(path)) return values;
        directory.verifyContained(path);
        List<String> lines = java.nio.file.Files.readAllLines(path, StandardCharsets.UTF_8);
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).isBlank()) continue;
            JsonNode node;
            try { node = MAPPER.readTree(lines.get(index)); }
            catch (Exception failure) { throw new IllegalStateException("invalid tombstone line " + (index + 1), failure); }
            Tombstone value = new Tombstone(node.path("tombstoneId").asText(), node.path("sessionId").asText(),
                    Instant.parse(node.path("deletedAt").asText()), node.path("actor").asText(),
                    node.path("reason").asText(), node.path("commitSequence").asLong());
            Tombstone old = values.putIfAbsent(value.sessionId(), value);
            if (old != null && !old.equals(value)) throw new IllegalStateException("conflicting tombstone for " + value.sessionId());
        }
        return values;
    }

    private void append(Tombstone value) throws Exception {
        ObjectNode node = MAPPER.createObjectNode(); node.put("formatVersion", 1);
        node.put("tombstoneId", value.tombstoneId()); node.put("sessionId", value.sessionId());
        node.put("deletedAt", value.deletedAt().toString()); node.put("actor", value.actor());
        node.put("reason", value.reason()); node.put("commitSequence", value.commitSequence());
        byte[] bytes = (MAPPER.writeValueAsString(node) + "\n").getBytes(StandardCharsets.UTF_8);
        directory.verifyContained(path);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
        }
        directory.secureFile(path);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
    }

    public record Tombstone(String tombstoneId, String sessionId, Instant deletedAt,
                            String actor, String reason, long commitSequence) {
        public Tombstone {
            require(tombstoneId, "tombstoneId"); require(sessionId, "sessionId");
            Objects.requireNonNull(deletedAt, "deletedAt"); require(actor, "actor"); require(reason, "reason");
            if (commitSequence < 0) throw new IllegalArgumentException("commitSequence must be non-negative");
        }
    }
}
