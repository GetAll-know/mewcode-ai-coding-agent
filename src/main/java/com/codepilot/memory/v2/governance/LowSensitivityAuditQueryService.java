package com.codepilot.memory.v2.governance;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Read-only audit projection that deliberately omits scope, actor, reason and idempotency data. */
public final class LowSensitivityAuditQueryService {
    private final List<ManagementAuditStore> stores;

    public LowSensitivityAuditQueryService(List<ManagementAuditStore> stores) {
        if (stores == null || stores.isEmpty()) throw new IllegalArgumentException("at least one audit store is required");
        this.stores = List.copyOf(stores);
    }

    public AuditPage query(AuditQuery query) throws Exception {
        Objects.requireNonNull(query, "query");
        ArrayList<AuditSummary> values = new ArrayList<>();
        try {
            for (ManagementAuditStore store : stores) {
                for (ManagementAuditStore.AuditEntry entry : store.all()) {
                    AuditOperation operation = operation(entry.operation());
                    AuditOutcome outcome = outcome(entry.outcome());
                    if (!query.operations().isEmpty() && !query.operations().contains(operation)) continue;
                    if (!query.outcomes().isEmpty() && !query.outcomes().contains(outcome)) continue;
                    if (query.fromInclusive() != null && entry.time().isBefore(query.fromInclusive())) continue;
                    if (query.toExclusive() != null && !entry.time().isBefore(query.toExclusive())) continue;
                    values.add(new AuditSummary(entry.auditId(), entry.time(), operation,
                            fingerprint(entry.targetId()), entry.beforeRevision(), entry.afterRevision(), outcome));
                }
            }
        } catch (Exception ignored) {
            throw new AuditUnavailableException();
        }
        values.sort(Comparator.comparing(AuditSummary::time).reversed().thenComparing(AuditSummary::auditId));
        int offset = parseCursor(query.cursor(), values.size());
        int end = Math.min(values.size(), offset + query.limit());
        return new AuditPage(values.subList(offset, end), end < values.size() ? Integer.toString(end) : "");
    }

    private static AuditOperation operation(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "remember" -> AuditOperation.REMEMBER;
            case "confirm" -> AuditOperation.CONFIRM;
            case "correct" -> AuditOperation.CORRECT;
            case "retract" -> AuditOperation.RETRACT;
            case "archive", "maintenance-archive" -> AuditOperation.ARCHIVE;
            case "restore", "maintenance-restore" -> AuditOperation.RESTORE;
            case "forget-session", "delete-session" -> AuditOperation.FORGET_SESSION;
            case "rebuild-index" -> AuditOperation.REBUILD_INDEX;
            default -> AuditOperation.OTHER;
        };
    }

    private static AuditOutcome outcome(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "recorded", "created" -> AuditOutcome.RECORDED;
            case "activated", "restored" -> AuditOutcome.ACTIVE;
            case "superseded" -> AuditOutcome.SUPERSEDED;
            case "retracted" -> AuditOutcome.RETRACTED;
            case "archived" -> AuditOutcome.ARCHIVED;
            case "rejected", "failed" -> AuditOutcome.REJECTED;
            default -> AuditOutcome.OTHER;
        };
    }

    private static String fingerprint(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot fingerprint audit target");
        }
    }

    private static int parseCursor(String cursor, int size) {
        if (cursor == null || cursor.isBlank()) return 0;
        try {
            int value = Integer.parseInt(cursor);
            if (value < 0 || value > size) throw new IllegalArgumentException("invalid audit cursor");
            return value;
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid audit cursor");
        }
    }

    public record AuditQuery(Set<AuditOperation> operations, Set<AuditOutcome> outcomes,
                             Instant fromInclusive, Instant toExclusive, int limit, String cursor) {
        public AuditQuery {
            operations = operations == null ? Set.of() : Set.copyOf(operations);
            outcomes = outcomes == null ? Set.of() : Set.copyOf(outcomes);
            if (fromInclusive != null && toExclusive != null && !fromInclusive.isBefore(toExclusive)) {
                throw new IllegalArgumentException("invalid audit time range");
            }
            if (limit <= 0 || limit > 500) throw new IllegalArgumentException("audit limit must be between one and 500");
            cursor = cursor == null ? "" : cursor;
        }
    }

    public record AuditPage(List<AuditSummary> entries, String nextCursor) {
        public AuditPage { entries = List.copyOf(entries); nextCursor = nextCursor == null ? "" : nextCursor; }
    }
    public record AuditSummary(String auditId, Instant time, AuditOperation operation,
                               String targetFingerprint, long beforeRevision,
                               long afterRevision, AuditOutcome outcome) { }
    public enum AuditOperation { REMEMBER, CONFIRM, CORRECT, RETRACT, ARCHIVE, RESTORE, FORGET_SESSION, REBUILD_INDEX, OTHER }
    public enum AuditOutcome { RECORDED, ACTIVE, SUPERSEDED, RETRACTED, ARCHIVED, REJECTED, OTHER }

    public static final class AuditUnavailableException extends Exception {
        public AuditUnavailableException() { super("audit data is unavailable"); }
    }
}
