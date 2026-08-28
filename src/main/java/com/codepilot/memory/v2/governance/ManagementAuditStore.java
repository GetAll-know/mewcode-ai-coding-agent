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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Separate retention stream for explicit governance operations. */
public final class ManagementAuditStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path path;
    private final Path lockPath;
    private final Duration timeout;

    public ManagementAuditStore(Path stateRoot) throws Exception {
        this(stateRoot, Duration.ofSeconds(5));
    }

    public ManagementAuditStore(Path stateRoot, Duration timeout) throws Exception {
        directory = new SecureStateDirectory(stateRoot); this.timeout = Objects.requireNonNull(timeout, "timeout");
        path = directory.resolveFile("audit.jsonl"); lockPath = directory.resolveFile("audit.lock");
    }

    public AuditEntry append(String operation, String scopeKey, String targetId,
                             String actor, String reason, boolean confirmed) throws Exception {
        return append(UUID.randomUUID().toString(), operation, scopeKey, targetId, actor, reason,
                0, 0, "recorded", confirmed);
    }

    public AuditEntry append(String idempotencyKey, String operation, String scopeKey, String targetId,
                             String actor, String reason, long beforeRevision, long afterRevision,
                             String outcome, boolean confirmed) throws Exception {
        require(idempotencyKey, "idempotencyKey");
        require(operation, "operation"); require(scopeKey, "scopeKey"); require(targetId, "targetId"); require(actor, "actor");
        require(outcome, "outcome");
        if (idempotencyKey.length() > 512 || operation.length() > 128 || scopeKey.length() > 512
                || targetId.length() > 512 || actor.length() > 256 || outcome.length() > 128) {
            throw new IllegalArgumentException("audit field exceeds storage bound");
        }
        if (beforeRevision < 0 || afterRevision < 0) throw new IllegalArgumentException("audit revisions must be non-negative");
        if (reason != null && reason.length() > 1024) throw new IllegalArgumentException("audit reason exceeds storage bound");
        if (!confirmed) throw new IllegalArgumentException("governance operation requires explicit confirmation");
        String safeReason = com.codepilot.security.SensitiveText.redact(reason == null ? "" : reason).text();
        String safeActor = com.codepilot.security.SensitiveText.redact(actor).text();
        return BoundedFileLock.execute(lockPath, timeout, () -> {
            for (AuditEntry existing : load()) {
                if (existing.idempotencyKey().equals(idempotencyKey)) {
                    if (!existing.operation().equals(operation) || !existing.scopeKey().equals(scopeKey)
                            || !existing.targetId().equals(targetId)) {
                        throw new IllegalStateException("audit idempotency key was reused for another target");
                    }
                    return existing;
                }
            }
            AuditEntry entry = new AuditEntry(UUID.randomUUID().toString(), Instant.now(), operation,
                    scopeKey, targetId, safeActor, safeReason, true,
                    idempotencyKey, beforeRevision, afterRevision, outcome);
            ObjectNode node = MAPPER.createObjectNode(); node.put("formatVersion", 1); node.put("auditId", entry.auditId());
            node.put("time", entry.time().toString()); node.put("operation", entry.operation()); node.put("scopeKey", entry.scopeKey());
            node.put("targetId", entry.targetId()); node.put("actor", entry.actor()); node.put("reason", entry.reason());
            node.put("confirmed", true); node.put("idempotencyKey", entry.idempotencyKey());
            node.put("beforeRevision", entry.beforeRevision()); node.put("afterRevision", entry.afterRevision());
            node.put("outcome", entry.outcome());
            byte[] bytes = (MAPPER.writeValueAsString(node) + "\n").getBytes(StandardCharsets.UTF_8);
            directory.verifyContained(path);
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
            directory.secureFile(path); return entry;
        });
    }

    public List<AuditEntry> all() throws Exception {
        return BoundedFileLock.execute(lockPath, timeout, this::load);
    }

    private List<AuditEntry> load() throws Exception {
            ArrayList<AuditEntry> result = new ArrayList<>();
            if (!java.nio.file.Files.exists(path)) return result;
            directory.verifyContained(path);
            int line = 0;
            for (String raw : java.nio.file.Files.readAllLines(path, StandardCharsets.UTF_8)) {
                line++; if (raw.isBlank()) continue;
                try {
                    JsonNode node = MAPPER.readTree(raw);
                    result.add(new AuditEntry(node.path("auditId").asText(), Instant.parse(node.path("time").asText()),
                            node.path("operation").asText(), node.path("scopeKey").asText(), node.path("targetId").asText(),
                            node.path("actor").asText(), node.path("reason").asText(""), node.path("confirmed").asBoolean(),
                            node.path("idempotencyKey").asText(node.path("auditId").asText()),
                            node.path("beforeRevision").asLong(), node.path("afterRevision").asLong(),
                            node.path("outcome").asText("recorded")));
                } catch (Exception failure) { throw new IllegalStateException("invalid audit line " + line, failure); }
            }
            return List.copyOf(result);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
    }
    public record AuditEntry(String auditId, Instant time, String operation, String scopeKey,
                             String targetId, String actor, String reason, boolean confirmed,
                             String idempotencyKey, long beforeRevision, long afterRevision, String outcome) {
        public AuditEntry {
            require(auditId, "auditId"); Objects.requireNonNull(time, "time"); require(operation, "operation");
            require(scopeKey, "scopeKey"); require(targetId, "targetId"); require(actor, "actor");
            require(idempotencyKey, "idempotencyKey"); require(outcome, "outcome");
            if (beforeRevision < 0 || afterRevision < 0) throw new IllegalArgumentException("audit revisions must be non-negative");
            reason = reason == null ? "" : reason;
        }
    }
}
