package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.governance.ManagementAuditStore;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Profile-scoped Memory V2 facade over the append-only scope stores. */
public final class DefaultMemoryService implements MemoryService {
    private final MemoryConfig config;
    private final ScopedMemoryStore stores;
    private final MemoryContextService contexts;
    private final Map<MemoryScope, String> writableScopes;
    private final Map<String, ManagementAuditStore> audits;
    private final Clock clock;
    private final boolean encryptedSensitiveStorageAvailable;

    public DefaultMemoryService(MemoryConfig config, ScopedMemoryStore stores,
                                MemoryContextService contexts,
                                Map<MemoryScope, String> writableScopes,
                                Map<String, ManagementAuditStore> audits) {
        this(config, stores, contexts, writableScopes, audits, Clock.systemUTC());
    }

    public DefaultMemoryService(MemoryConfig config, ScopedMemoryStore stores,
                                MemoryContextService contexts,
                                Map<MemoryScope, String> writableScopes,
                                Map<String, ManagementAuditStore> audits,
                                boolean encryptedSensitiveStorageAvailable) {
        this(config, stores, contexts, writableScopes, audits, Clock.systemUTC(),
                encryptedSensitiveStorageAvailable);
    }

    DefaultMemoryService(MemoryConfig config, ScopedMemoryStore stores,
                         MemoryContextService contexts,
                         Map<MemoryScope, String> writableScopes,
                         Map<String, ManagementAuditStore> audits, Clock clock) {
        this(config, stores, contexts, writableScopes, audits, clock, false);
    }

    DefaultMemoryService(MemoryConfig config, ScopedMemoryStore stores,
                         MemoryContextService contexts,
                         Map<MemoryScope, String> writableScopes,
                         Map<String, ManagementAuditStore> audits, Clock clock,
                         boolean encryptedSensitiveStorageAvailable) {
        this.config = java.util.Objects.requireNonNull(config, "config");
        this.stores = java.util.Objects.requireNonNull(stores, "stores");
        this.contexts = java.util.Objects.requireNonNull(contexts, "contexts");
        this.writableScopes = writableScopes == null ? Map.of() : Map.copyOf(writableScopes);
        this.audits = audits == null ? Map.of() : Map.copyOf(audits);
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
        this.encryptedSensitiveStorageAvailable = encryptedSensitiveStorageAvailable;
    }

    @Override public MemoryContext prepareTurn(MemoryQuery query) {
        if (!config.enabled()) return MemoryContext.empty("memory-disabled");
        int dynamicLimit = config.maxInjectedTokens();
        if (query.modelContextWindow() > 0) {
            int percent = query.workingMemory().compacted() ? 12 : 8;
            dynamicLimit = (int) Math.min(Integer.MAX_VALUE,
                    (long) query.modelContextWindow() * percent / 100);
        }
        int total = Math.min(config.maxInjectedTokens(),
                Math.min(dynamicLimit, query.remainingContextTokens()));
        if (total <= 0) return MemoryContext.empty("retrieval-v1");
        return contexts.prepare(query, new RetrievalBudget(total,
                Math.min(config.fixedContextTokens(), total), 500,
                config.maxInjectedItems(), config.recallDeadline()));
    }

    @Override public synchronized WriteResult remember(RememberCommand command) throws Exception {
        requireWritable();
        java.util.Objects.requireNonNull(command, "command");
        String idempotencyKey = required(command.idempotencyKey(), "idempotencyKey");
        String expectedScope = writableScope(command.scope());
        if (!expectedScope.equals(command.scopeKey())) throw new IllegalArgumentException("scopeKey does not match the selected scope");
        validateSensitivity(command.sensitivity());
        String title = required(command.title(), "title").strip();
        String content = required(command.content(), "content").strip();
        String normalizedKey = normalize(title);
        String contentHash = hash(normalize(content));
        var sameType = stores.allCurrent().stream()
                .filter(record -> record.scopeKey().equals(command.scopeKey()))
                .filter(record -> record.type() == command.type())
                .toList();
        for (MemoryRecord record : sameType) {
            if (record.contentHash().equals(contentHash)) {
                if (command.evidence() != null && record.evidenceSet().stream().noneMatch(value ->
                        value.evidenceId().equals(command.evidence().evidenceId()))) {
                    audit(record.scopeKey(), "attach-evidence", record.id(), actor(command.metadata()),
                            reason(command.metadata(), "duplicate-claim"));
                    stores.storeFor(record.scopeKey()).appendEvent(idempotencyKey,
                            MemoryEventTypes.EVIDENCE_ATTACHED, false,
                            MemoryEventPayloads.evidenceAttached(record.id(), command.evidence()), clock.instant());
                }
                MemoryRecord current = stores.require(record.id());
                MemoryRecord currentSnapshot = current;
                boolean conflictingActive = sameType.stream()
                        .filter(other -> !other.id().equals(currentSnapshot.id()))
                        .anyMatch(other -> other.status() == MemoryStatus.ACTIVE
                                && other.normalizedKey().equals(currentSnapshot.normalizedKey()));
                if (current.status() == MemoryStatus.CANDIDATE && !conflictingActive) {
                    stores.storeFor(current.scopeKey()).appendEvent(idempotencyKey + ":activated",
                            MemoryEventTypes.ACTIVATED, false,
                            MemoryEventPayloads.memory(current.id()), clock.instant());
                    current = stores.require(current.id());
                }
                return result(current, true, "duplicate-claim");
            }
        }
        var existing = sameType.stream()
                .filter(record -> record.normalizedKey().equals(normalizedKey))
                .toList();
        boolean conflict = existing.stream().anyMatch(record -> record.status() == MemoryStatus.ACTIVE);
        Instant now = clock.instant();
        UUID id = UUID.nameUUIDFromBytes(("memory-remember:" + idempotencyKey)
                .getBytes(StandardCharsets.UTF_8));
        MemoryRecord keyedRecord = stores.allCurrent().stream()
                .filter(record -> record.id().equals(id)).findFirst().orElse(null);
        if (keyedRecord != null) {
            throw new IllegalStateException("remember idempotency key belongs to another claim");
        }
        MemoryRecord candidate = new MemoryRecord(id, 1, command.scope(), command.scopeKey(),
                java.util.Objects.requireNonNull(command.type(), "type"), MemoryStatus.CANDIDATE,
                title, content, normalizedKey, unit(command.importance(), "importance"),
                command.evidence() == null ? 1 : 1, now, command.validUntil(), now, now,
                null, 0, command.evidence() == null ? List.of() : List.of(command.evidence()),
                conflict ? existing.stream().filter(record -> record.status() == MemoryStatus.ACTIVE)
                        .map(record -> new MemoryRelation(RelationType.CONTRADICTS, record.id())).toList() : List.of(),
                command.sensitivity() == null ? Sensitivity.INTERNAL : command.sensitivity(),
                contentHash, command.metadata());
        var store = stores.storeFor(command.scopeKey());
        audit(command.scopeKey(), "remember", id, actor(command.metadata()),
                reason(command.metadata(), conflict ? "candidate-conflict" : "explicit-memory"));
        store.appendEvent(idempotencyKey + ":created", MemoryEventTypes.CANDIDATE_CREATED,
                false, MemoryEventPayloads.created(candidate), now);
        if (!conflict) {
            store.appendEvent(idempotencyKey + ":activated", MemoryEventTypes.ACTIVATED,
                    false, MemoryEventPayloads.memory(id), now);
        }
        MemoryRecord current = stores.require(id);
        return result(current, false, conflict ? "conflict-needs-confirmation" : "activated");
    }

    @Override public synchronized WriteResult confirm(ConfirmCommand command) throws Exception {
        requireWritable();
        java.util.Objects.requireNonNull(command, "command");
        String key = required(command.idempotencyKey(), "idempotencyKey");
        MemoryRecord candidate = stores.require(command.memoryId());
        if (candidate.status() == MemoryStatus.ACTIVE) {
            stores.storeFor(candidate.scopeKey()).appendEvent(key + ":feedback",
                    MemoryEventTypes.FEEDBACK_RECORDED, false,
                    MemoryEventPayloads.feedbackRecorded(candidate.id(), evidenceSession(command.evidence()),
                            FeedbackKind.CONFIRMED.name(), key), clock.instant());
            return result(stores.require(candidate.id()), true, "already-active");
        }
        if (candidate.status() != MemoryStatus.CANDIDATE) throw new IllegalStateException("only a candidate can be confirmed");
        var store = stores.storeFor(candidate.scopeKey());
        audit(candidate.scopeKey(), "confirm", candidate.id(), System.getProperty("user.name", "user"),
                "explicit-confirmation");
        if (command.evidence() != null) store.appendEvent(key + ":evidence",
                MemoryEventTypes.EVIDENCE_ATTACHED, false,
                MemoryEventPayloads.evidenceAttached(candidate.id(), command.evidence()), clock.instant());
        store.appendEvent(key + ":activated",
                MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(candidate.id()), clock.instant());
        store.appendEvent(key + ":feedback", MemoryEventTypes.FEEDBACK_RECORDED, false,
                MemoryEventPayloads.feedbackRecorded(candidate.id(), evidenceSession(command.evidence()),
                        FeedbackKind.CONFIRMED.name(), key), clock.instant());
        return result(stores.require(candidate.id()), false, "confirmed");
    }

    @Override public synchronized WriteResult correct(CorrectCommand command) throws Exception {
        requireWritable();
        java.util.Objects.requireNonNull(command, "command");
        MemoryRecord old = stores.require(command.memoryId());
        String key = required(command.idempotencyKey(), "idempotencyKey");
        String title = required(command.replacementTitle(), "replacementTitle").strip();
        String content = required(command.replacementContent(), "replacementContent").strip();
        UUID replacementId = UUID.nameUUIDFromBytes(("memory-correction:" + key)
                .getBytes(StandardCharsets.UTF_8));
        MemoryRecord replacement = stores.allCurrent().stream()
                .filter(record -> record.id().equals(replacementId)).findFirst().orElse(null);
        var store = stores.storeFor(old.scopeKey());
        UUID oldId = old.id();
        if (replacement != null && (!replacement.scopeKey().equals(old.scopeKey())
                || !replacement.contentHash().equals(hash(normalize(content)))
                || replacement.relations().stream().noneMatch(relation ->
                relation.type() == RelationType.SUPERSEDES && relation.targetId().equals(oldId)))) {
            throw new IllegalStateException("correction idempotency key belongs to another operation");
        }
        if (replacement == null) {
            if (old.status() != MemoryStatus.ACTIVE) {
                throw new IllegalStateException("only an active memory can be corrected");
            }
            Instant createdAt = clock.instant();
            replacement = new MemoryRecord(replacementId, 1, old.scope(), old.scopeKey(), old.type(),
                    MemoryStatus.CANDIDATE, title, content, normalize(title), old.importance(), 1,
                    createdAt, old.validUntil(), createdAt, createdAt, null, 0,
                    command.evidence() == null ? List.of() : List.of(command.evidence()),
                    List.of(new MemoryRelation(RelationType.SUPERSEDES, old.id())), old.sensitivity(),
                    hash(normalize(content)), old.metadata());
            audit(old.scopeKey(), "correct", old.id(), System.getProperty("user.name", "user"),
                    "explicit-correction:" + replacementId);
            store.appendEvent(key + ":created", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(replacement), createdAt);
            replacement = stores.require(replacementId);
        }
        if (replacement.status() == MemoryStatus.CANDIDATE) {
            store.appendEvent(key + ":activated", MemoryEventTypes.ACTIVATED, false,
                    MemoryEventPayloads.memory(replacementId), clock.instant());
        }
        store.appendEvent(key + ":feedback", MemoryEventTypes.FEEDBACK_RECORDED, false,
                MemoryEventPayloads.feedbackRecorded(replacementId, evidenceSession(command.evidence()),
                        FeedbackKind.CORRECTED.name(), key), clock.instant());
        old = stores.require(old.id());
        boolean related = old.relations().stream().anyMatch(relation ->
                relation.type() == RelationType.RELATED_TO && relation.targetId().equals(replacementId));
        if (!related) {
            Instant revisedAt = clock.instant();
            MemoryRecord revisedOld = copyWithRelations(old, append(old.relations(),
                    new MemoryRelation(RelationType.RELATED_TO, replacementId)), old.revision() + 1, revisedAt);
            store.appendEvent(key + ":old-relation", MemoryEventTypes.REVISED, false,
                    MemoryEventPayloads.revised(revisedOld), revisedAt);
            old = stores.require(old.id());
        }
        if (old.status() == MemoryStatus.ACTIVE) {
            store.appendEvent(key + ":superseded", MemoryEventTypes.SUPERSEDED, false,
                    MemoryEventPayloads.memory(old.id()), clock.instant());
        }
        return result(stores.require(replacementId), false, "superseded:" + old.id());
    }

    @Override public synchronized WriteResult retract(RetractCommand command) throws Exception {
        requireWritable();
        java.util.Objects.requireNonNull(command, "command");
        if (!command.confirmed()) throw new IllegalArgumentException("memory retraction requires explicit confirmation");
        MemoryRecord record = stores.require(command.memoryId());
        ManagementAuditStore audit = audits.get(record.scopeKey());
        if (audit == null) throw new IllegalStateException("audit store is unavailable for memory scope");
        audit.append("retract", record.scopeKey(), record.id().toString(),
                required(command.operator(), "operator"), command.reason(), true);
        stores.storeFor(record.scopeKey()).appendEvent(required(command.idempotencyKey(), "idempotencyKey"),
                MemoryEventTypes.RETRACTED, false, MemoryEventPayloads.memory(record.id()), clock.instant());
        return result(stores.require(record.id()), false, "retracted");
    }

    @Override public synchronized void feedback(RecallFeedback feedback) throws Exception {
        java.util.Objects.requireNonNull(feedback, "feedback");
        String injectionId = required(feedback.injectionEventId(), "injectionEventId");
        for (UUID id : feedback.memoryIds() == null ? java.util.Set.<UUID>of() : feedback.memoryIds()) {
            MemoryRecord record = stores.require(id);
            var store = stores.storeFor(record.scopeKey());
            if (feedback.kind() == FeedbackKind.USED) {
                store.appendEvent("usage:" + injectionId + ":" + id, MemoryEventTypes.USAGE_OBSERVED,
                        false, MemoryEventPayloads.usageObserved(id, injectionId, clock.instant()), clock.instant());
            } else if (feedback.kind() == FeedbackKind.CO_OCCURRED) {
                store.appendEvent("cooccurrence:" + injectionId + ":" + id,
                        MemoryEventTypes.TASK_COOCCURRENCE_OBSERVED, false,
                        MemoryEventPayloads.taskCooccurrenceObserved(id, feedback.sessionId(), injectionId),
                        clock.instant());
            } else {
                store.appendEvent("feedback:" + injectionId + ":" + id + ":" + feedback.kind(),
                        MemoryEventTypes.FEEDBACK_RECORDED, false,
                        MemoryEventPayloads.feedbackRecorded(id, feedback.sessionId(),
                                feedback.kind().name(), injectionId), clock.instant());
            }
        }
    }

    @Override public MemoryPage inspect(MemoryFilter filter) throws Exception { return stores.current(filter); }

    private void requireWritable() {
        if (!config.enabled()) throw new IllegalStateException("memory is in read-only mode");
    }
    private String writableScope(MemoryScope scope) {
        String value = writableScopes.get(scope);
        if (value == null) throw new IllegalStateException(scope + " memory is not writable");
        return value;
    }
    private void validateSensitivity(Sensitivity sensitivity) {
        Sensitivity value = sensitivity == null ? Sensitivity.INTERNAL : sensitivity;
        if (value == Sensitivity.SECRET) throw new IllegalArgumentException("SECRET memory is forbidden");
        if (value == Sensitivity.SENSITIVE
                && (!config.encryptedSensitiveMemoryEnabled() || !encryptedSensitiveStorageAvailable)) {
            throw new IllegalArgumentException("SENSITIVE memory requires encrypted storage support");
        }
    }
    private static WriteResult result(MemoryRecord record, boolean duplicate, String reason) {
        return new WriteResult(record.id(), record.revision(), record.status(), duplicate, reason);
    }
    private void audit(String scopeKey, String operation, UUID targetId,
                       String actor, String reason) throws Exception {
        ManagementAuditStore audit = audits.get(scopeKey);
        if (audit == null) throw new IllegalStateException("audit store is unavailable for memory scope");
        audit.append(operation, scopeKey, targetId.toString(), actor, reason, true);
    }
    private static String actor(Map<String, String> metadata) {
        String configured = metadata == null ? "" : metadata.getOrDefault("actor", "");
        return configured.isBlank() ? System.getProperty("user.name", "user") : configured;
    }
    private static String reason(Map<String, String> metadata, String fallback) {
        if (metadata == null) return fallback;
        for (String key : List.of("reason", "entryPoint", "migrationRule", "admissionReason")) {
            String value = metadata.getOrDefault(key, "");
            if (!value.isBlank()) return value;
        }
        return fallback;
    }
    private static String evidenceSession(EvidenceRef evidence) {
        return evidence == null ? "unknown" : evidence.sessionId();
    }
    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new IllegalStateException("cannot hash memory content", failure); }
    }
    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
    private static double unit(double value, String field) {
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException(field + " must be between 0 and 1");
        return value;
    }
    private static List<MemoryRelation> append(List<MemoryRelation> values, MemoryRelation relation) {
        var result = new ArrayList<>(values); result.add(relation); return List.copyOf(result);
    }
    private static MemoryRecord copyWithRelations(MemoryRecord old, List<MemoryRelation> relations,
                                                   long revision, Instant updatedAt) {
        return new MemoryRecord(old.id(), revision, old.scope(), old.scopeKey(), old.type(), old.status(),
                old.title(), old.content(), old.normalizedKey(), old.importance(), old.confidence(),
                old.validFrom(), old.validUntil(), old.createdAt(), updatedAt, old.lastInjectedAt(),
                old.injectionCount(), old.evidenceSet(), relations, old.sensitivity(), old.contentHash(), old.metadata());
    }
}
