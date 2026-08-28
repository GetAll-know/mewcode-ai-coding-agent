package com.codepilot.memory.v2.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.model.MemoryRecordJson;

import java.time.Instant;
import java.util.*;

/** Deterministic current-state projection. It contains no persistence logic. */
public final class MemoryProjection {
    private final LinkedHashMap<UUID, MemoryRecord> records = new LinkedHashMap<>();
    private final HashSet<String> observedInjectionEvents = new HashSet<>();

    public void apply(MemoryEvent event) throws MemoryStoreCorruptionException {
        if (!MemoryEventTypes.isKnown(event.eventType())) return;
        JsonNode payload = event.payload();
        try {
            switch (event.eventType()) {
                case MemoryEventTypes.CANDIDATE_CREATED -> create(scopedRecord(event, payload));
                case MemoryEventTypes.ACTIVATED -> status(payload, MemoryStatus.ACTIVE, event.time());
                case MemoryEventTypes.REVISED -> revise(scopedRecord(event, payload));
                case MemoryEventTypes.EVIDENCE_ATTACHED -> attach(payload, event.time());
                case MemoryEventTypes.EVIDENCE_REMOVED -> removeEvidence(payload, event.time());
                case MemoryEventTypes.SUPERSEDED -> status(payload, MemoryStatus.SUPERSEDED, event.time());
                case MemoryEventTypes.RETRACTED -> status(payload, MemoryStatus.RETRACTED, event.time());
                case MemoryEventTypes.ARCHIVED -> status(payload, MemoryStatus.ARCHIVED, event.time());
                case MemoryEventTypes.USAGE_OBSERVED -> usage(payload, event.time());
                case MemoryEventTypes.FEEDBACK_RECORDED -> feedback(payload, event.time());
                case MemoryEventTypes.TASK_COOCCURRENCE_OBSERVED -> cooccurrence(payload);
                default -> { }
            }
        } catch (RuntimeException failure) {
            throw new MemoryStoreCorruptionException("invalid payload for " + event.eventType()
                    + " at sequence " + event.sequence(), failure);
        }
    }

    public List<MemoryRecord> records() { return List.copyOf(records.values()); }
    public Optional<MemoryRecord> find(UUID id) { return Optional.ofNullable(records.get(id)); }

    public MemoryProjection copy() {
        MemoryProjection result = new MemoryProjection();
        result.records.putAll(records);
        result.observedInjectionEvents.addAll(observedInjectionEvents);
        return result;
    }

    /** Applies the deletion overlay without inventing event revisions. */
    public void hideDeletedSessions(Set<String> deletedSessionIds) {
        if (deletedSessionIds == null || deletedSessionIds.isEmpty()) return;
        for (var entry : new ArrayList<>(records.entrySet())) {
            MemoryRecord old = entry.getValue();
            ArrayList<EvidenceRef> evidence = new ArrayList<>();
            boolean changed = false;
            for (EvidenceRef item : old.evidenceSet()) {
                if (deletedSessionIds.contains(item.sessionId()) && item.status() == EvidenceStatus.ACTIVE) {
                    evidence.add(new EvidenceRef(item.evidenceId(), item.sessionId(), item.eventSequences(),
                            item.sourceAuthority(), item.policyVersion(), item.modelId(), item.contentHash(), EvidenceStatus.REMOVED));
                    changed = true;
                } else evidence.add(item);
            }
            if (!changed) continue;
            MemoryStatus status = evidence.stream().anyMatch(item -> item.status() == EvidenceStatus.ACTIVE)
                    ? old.status() : MemoryStatus.RETRACTED;
            records.put(entry.getKey(), copy(old, old.revision(), status, old.updatedAt(),
                    old.lastInjectedAt(), old.injectionCount(), evidence));
        }
    }

    private void create(MemoryRecord record) {
        if (record.revision() != 1 || record.status() != MemoryStatus.CANDIDATE) {
            throw new IllegalArgumentException("created memory must be revision-one candidate");
        }
        if (records.putIfAbsent(record.id(), record) != null) throw new IllegalArgumentException("memory already exists: " + record.id());
    }
    private void revise(MemoryRecord updated) {
        MemoryRecord old = require(updated.id());
        if (updated.revision() != old.revision() + 1) throw new IllegalArgumentException("revision is not continuous");
        if (!old.scopeKey().equals(updated.scopeKey()) || old.scope() != updated.scope()) throw new IllegalArgumentException("memory scope is immutable");
        if (old.type() != updated.type() || old.status() != updated.status() || !old.createdAt().equals(updated.createdAt())) {
            throw new IllegalArgumentException("type, status and creation time are immutable in Revised");
        }
        records.put(updated.id(), updated);
    }
    private void status(JsonNode payload, MemoryStatus status, Instant time) {
        UUID id = id(payload); MemoryRecord old = require(id);
        boolean valid = switch (status) {
            case ACTIVE -> old.status() == MemoryStatus.CANDIDATE || old.status() == MemoryStatus.ARCHIVED;
            case SUPERSEDED -> old.status() == MemoryStatus.ACTIVE;
            case RETRACTED -> old.status() == MemoryStatus.ACTIVE || old.status() == MemoryStatus.CANDIDATE;
            case ARCHIVED -> old.status() == MemoryStatus.ACTIVE;
            case CANDIDATE -> false;
        };
        if (!valid) throw new IllegalArgumentException("invalid memory state transition: " + old.status() + " -> " + status);
        records.put(id, copy(old, old.revision() + 1, status, time, old.lastInjectedAt(), old.injectionCount(), old.evidenceSet()));
    }
    private void attach(JsonNode payload, Instant time) {
        UUID id = id(payload); MemoryRecord old = require(id);
        EvidenceRef added = MemoryRecordJson.readEvidence(payload.path("evidence"));
        if (old.evidenceSet().stream().anyMatch(item -> item.evidenceId().equals(added.evidenceId()))) return;
        ArrayList<EvidenceRef> values = new ArrayList<>(old.evidenceSet()); values.add(added);
        records.put(id, copy(old, old.revision() + 1, old.status(), time, old.lastInjectedAt(), old.injectionCount(), values));
    }
    private void removeEvidence(JsonNode payload, Instant time) {
        UUID id = id(payload); MemoryRecord old = require(id); String evidenceId = required(payload, "evidenceId");
        ArrayList<EvidenceRef> values = new ArrayList<>(); boolean found = false;
        for (EvidenceRef item : old.evidenceSet()) {
            if (item.evidenceId().equals(evidenceId) && item.status() != EvidenceStatus.REMOVED) {
                values.add(new EvidenceRef(item.evidenceId(), item.sessionId(), item.eventSequences(), item.sourceAuthority(),
                        item.policyVersion(), item.modelId(), item.contentHash(), EvidenceStatus.REMOVED)); found = true;
            } else values.add(item);
        }
        if (!found) return;
        MemoryStatus status = values.stream().anyMatch(item -> item.status() == EvidenceStatus.ACTIVE)
                ? old.status() : MemoryStatus.RETRACTED;
        records.put(id, copy(old, old.revision() + 1, status, time, old.lastInjectedAt(), old.injectionCount(), values));
    }
    private void usage(JsonNode payload, Instant time) {
        UUID id = id(payload); String sessionEventId = required(payload, "sessionEventId");
        if (!observedInjectionEvents.add(sessionEventId + ":" + id)) return;
        MemoryRecord old = require(id);
        Instant injectedAt = payload.hasNonNull("injectedAt") ? Instant.parse(payload.path("injectedAt").asText()) : time;
        records.put(id, copy(old, old.revision() + 1, old.status(), time, injectedAt, old.injectionCount() + 1, old.evidenceSet()));
    }
    private void feedback(JsonNode payload, Instant time) {
        UUID id = id(payload); String kind = required(payload, "kind");
        if (!Set.of("USED", "CONFIRMED", "CORRECTED", "IGNORED").contains(kind)) {
            throw new IllegalArgumentException("unknown memory feedback kind: " + kind);
        }
        MemoryRecord old = require(id);
        if (!kind.equals("CONFIRMED") && !kind.equals("CORRECTED")) return;
        LinkedHashMap<String, String> metadata = new LinkedHashMap<>(old.metadata());
        long verified;
        try { verified = Long.parseLong(metadata.getOrDefault("verifiedFeedback", "0")); }
        catch (NumberFormatException failure) { throw new IllegalArgumentException("invalid verifiedFeedback metadata", failure); }
        if (verified < 0 || verified == Long.MAX_VALUE) throw new IllegalArgumentException("invalid verifiedFeedback metadata");
        metadata.put("verifiedFeedback", Long.toString(verified + 1));
        records.put(id, new MemoryRecord(old.id(), old.revision() + 1, old.scope(), old.scopeKey(), old.type(), old.status(),
                old.title(), old.content(), old.normalizedKey(), old.importance(), old.confidence(), old.validFrom(),
                old.validUntil(), old.createdAt(), time, old.lastInjectedAt(), old.injectionCount(), old.evidenceSet(),
                old.relations(), old.sensitivity(), old.contentHash(), metadata));
    }
    private void cooccurrence(JsonNode payload) {
        require(id(payload));
        required(payload, "sessionId");
        required(payload, "terminalEventId");
        if (payload.path("attributed").asBoolean(true)) {
            throw new IllegalArgumentException("task cooccurrence must remain unattributed");
        }
    }
    private MemoryRecord require(UUID id) {
        MemoryRecord result = records.get(id); if (result == null) throw new IllegalArgumentException("unknown memory: " + id); return result;
    }
    private static UUID id(JsonNode payload) { return UUID.fromString(required(payload, "memoryId")); }
    private static MemoryRecord scopedRecord(MemoryEvent event, JsonNode payload) {
        MemoryRecord record = MemoryRecordJson.read(payload.path("record"));
        if (!event.scopeKey().equals(record.scopeKey())) throw new IllegalArgumentException("record scope differs from event scope");
        return record;
    }
    private static String required(JsonNode node, String field) {
        String value = node.path(field).asText(""); if (value.isBlank()) throw new IllegalArgumentException(field + " is required"); return value;
    }
    private static MemoryRecord copy(MemoryRecord old, long revision, MemoryStatus status, Instant updatedAt,
                                     Instant lastInjectedAt, long injectionCount, List<EvidenceRef> evidence) {
        return new MemoryRecord(old.id(), revision, old.scope(), old.scopeKey(), old.type(), status,
                old.title(), old.content(), old.normalizedKey(), old.importance(), old.confidence(),
                old.validFrom(), old.validUntil(), old.createdAt(), updatedAt, lastInjectedAt, injectionCount,
                evidence, old.relations(), old.sensitivity(), old.contentHash(), old.metadata());
    }
}
