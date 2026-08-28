package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.extraction.*;
import com.codepilot.memory.v2.governance.SessionTombstoneStore;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;
import com.codepilot.memory.v2.outbox.ProcedureCandidate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Idempotent candidate disposition under the Session deletion guard. */
public final class MemoryCandidateSink implements CandidateDispositionSink {
    private final ScopedMemoryStore stores;
    private final Map<MemoryScope, String> scopeKeys;
    private final SessionTombstoneStore tombstones;
    private final PersistentSkillOutbox outbox;
    private final int maxRetries;
    private final Clock clock;
    private final CandidateWriteObserver writeObserver;

    public MemoryCandidateSink(ScopedMemoryStore stores, Map<MemoryScope, String> scopeKeys,
                               SessionTombstoneStore tombstones, PersistentSkillOutbox outbox,
                               int maxRetries) {
        this(stores, scopeKeys, tombstones, outbox, maxRetries, Clock.systemUTC());
    }

    MemoryCandidateSink(ScopedMemoryStore stores, Map<MemoryScope, String> scopeKeys,
                        SessionTombstoneStore tombstones, PersistentSkillOutbox outbox,
                        int maxRetries, Clock clock) {
        this(stores, scopeKeys, tombstones, outbox, maxRetries, clock, CandidateWriteObserver.none());
    }

    MemoryCandidateSink(ScopedMemoryStore stores, Map<MemoryScope, String> scopeKeys,
                        SessionTombstoneStore tombstones, PersistentSkillOutbox outbox,
                        int maxRetries, Clock clock, CandidateWriteObserver writeObserver) {
        this.stores = java.util.Objects.requireNonNull(stores, "stores");
        this.scopeKeys = Map.copyOf(scopeKeys);
        this.tombstones = java.util.Objects.requireNonNull(tombstones, "tombstones");
        this.outbox = java.util.Objects.requireNonNull(outbox, "outbox");
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be non-negative");
        this.maxRetries = maxRetries;
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
        this.writeObserver = java.util.Objects.requireNonNull(writeObserver, "writeObserver");
    }

    @Override public void apply(ValidatedCandidate validated, AdmissionDecision decision,
                                long commitSequence) throws Exception {
        if (decision.action() == AdmissionAction.REJECT) return;
        MemoryCandidate candidate = validated.candidate();
        String scopeKey = scopeKeys.get(candidate.proposedScope());
        if (scopeKey == null) return;
        String claimHash = hash(normalize(candidate.atomicClaim()));
        String baseKey = "extract:" + validated.sessionId() + ":" + candidate.temporaryId()
                + ":" + LlmMemoryExtractor.EXTRACTOR_VERSION;
        if (decision.action() == AdmissionAction.ROUTE_TO_SKILL) {
            outbox.enqueueGuarded(new ProcedureCandidate(candidate.temporaryId(), validated.sessionId(),
                    scopeKey, LlmMemoryExtractor.EXTRACTOR_VERSION, claimHash,
                    candidate.evidenceEventSeqs(), candidate.atomicClaim(), candidate.title(),
                    "Use only when the recorded applicability and current project constraints still hold."),
                    maxRetries, () -> !tombstones.contains(validated.sessionId()));
            return;
        }
        String normalizedKey = normalize(candidate.title());
        List<MemoryRecord> sameType = stores.allCurrent().stream()
                .filter(record -> record.scopeKey().equals(scopeKey))
                .filter(record -> record.type() == candidate.proposedType())
                .toList();
        EvidenceRef evidence = evidence(validated, claimHash, commitSequence);
        for (MemoryRecord current : sameType) {
            if (current.contentHash().equals(claimHash)) {
                appendGuarded(current.scopeKey(), baseKey + ":evidence", MemoryEventTypes.EVIDENCE_ATTACHED,
                        MemoryEventPayloads.evidenceAttached(current.id(), evidence), validated.sessionId());
                writeObserver.afterDurableEvent(MemoryEventTypes.EVIDENCE_ATTACHED, current.scopeKey());
                return;
            }
        }
        List<MemoryRecord> sameKey = sameType.stream()
                .filter(record -> record.normalizedKey().equals(normalizedKey)).toList();
        boolean conflict = sameKey.stream().anyMatch(record -> record.status() == MemoryStatus.ACTIVE);
        UUID id = UUID.nameUUIDFromBytes(baseKey.getBytes(StandardCharsets.UTF_8));
        Instant now = clock.instant();
        var relations = sameKey.stream().filter(record -> record.status() == MemoryStatus.ACTIVE)
                .map(record -> new MemoryRelation(RelationType.CONTRADICTS, record.id())).toList();
        MemoryRecord record = new MemoryRecord(id, 1, candidate.proposedScope(), scopeKey,
                candidate.proposedType(), MemoryStatus.CANDIDATE, candidate.title(),
                candidate.atomicClaim(), normalizedKey, importance(candidate.proposedType()),
                candidate.confidence(), now, candidate.validUntil(), now, now, null, 0,
                List.of(evidence), relations, Sensitivity.INTERNAL, claimHash,
                Map.of("admissionReason", decision.reasonCode(),
                        "extractorVersion", LlmMemoryExtractor.EXTRACTOR_VERSION));
        appendGuarded(scopeKey, baseKey + ":created", MemoryEventTypes.CANDIDATE_CREATED,
                MemoryEventPayloads.created(record), validated.sessionId());
        writeObserver.afterDurableEvent(MemoryEventTypes.CANDIDATE_CREATED, scopeKey);
        if (decision.action() == AdmissionAction.ACTIVATE && !conflict) {
            appendGuarded(scopeKey, baseKey + ":activated", MemoryEventTypes.ACTIVATED,
                    MemoryEventPayloads.memory(id), validated.sessionId());
            writeObserver.afterDurableEvent(MemoryEventTypes.ACTIVATED, scopeKey);
        }
    }

    private void appendGuarded(String scopeKey, String idempotencyKey, String eventType,
                               boolean ignorable, com.fasterxml.jackson.databind.JsonNode payload,
                               String sessionId) throws Exception {
        stores.storeFor(scopeKey).appendEventGuarded(idempotencyKey, eventType, ignorable,
                payload, clock.instant(), () -> !tombstones.contains(sessionId));
    }

    private void appendGuarded(String scopeKey, String idempotencyKey, String eventType,
                               com.fasterxml.jackson.databind.JsonNode payload,
                               String sessionId) throws Exception {
        appendGuarded(scopeKey, idempotencyKey, eventType, false, payload, sessionId);
    }

    private static EvidenceRef evidence(ValidatedCandidate value, String claimHash,
                                        long commitSequence) {
        var authorities = new LinkedHashSet<String>();
        value.evidenceAuthorities().values().forEach(authority -> authorities.add(authority.name()));
        String evidenceId = UUID.nameUUIDFromBytes((value.sessionId() + ":"
                + value.candidate().temporaryId() + ":" + claimHash).getBytes(StandardCharsets.UTF_8)).toString();
        return new EvidenceRef(evidenceId, value.sessionId(), value.candidate().evidenceEventSeqs(),
                String.join(",", authorities), "memory-admission-v1", LlmMemoryExtractor.EXTRACTOR_VERSION,
                claimHash + ":commit:" + commitSequence, EvidenceStatus.ACTIVE);
    }

    private static double importance(MemoryType type) {
        return switch (type) {
            case CONSTRAINT, FEEDBACK -> .9;
            case DECISION, PREFERENCE -> .8;
            case EPISODE -> .6;
            case FACT -> .5;
        };
    }

    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new IllegalStateException("cannot hash candidate", failure); }
    }

    @FunctionalInterface
    interface CandidateWriteObserver {
        void afterDurableEvent(String eventType, String scopeKey) throws Exception;
        static CandidateWriteObserver none() { return (eventType, scopeKey) -> { }; }
    }
}
