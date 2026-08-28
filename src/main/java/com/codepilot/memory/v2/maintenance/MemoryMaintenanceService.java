package com.codepilot.memory.v2.maintenance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.ScopedMemoryStore;
import com.codepilot.memory.v2.api.AppendResult;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryRelation;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.RelationType;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Plans and executes non-destructive lifecycle maintenance against the append-only truth store. */
public final class MemoryMaintenanceService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final ScopedMemoryStore stores;
    private final LifecyclePolicy policy;
    private final Clock clock;
    private final MaintenanceStateStore states;

    public MemoryMaintenanceService(ScopedMemoryStore stores, LifecyclePolicy policy, Clock clock) {
        this(stores, policy, clock, null);
    }

    public MemoryMaintenanceService(ScopedMemoryStore stores, LifecyclePolicy policy, Clock clock,
                                    MaintenanceStateStore states) {
        this.stores = Objects.requireNonNull(stores, "stores");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.states = states;
    }

    /** Pure read: no event, projection, index or body is written. */
    public MaintenancePlan planArchive() throws Exception { return planArchive(clock.instant()); }

    public MaintenancePlan planArchive(Instant asOf) throws Exception {
        Objects.requireNonNull(asOf, "asOf");
        ArrayList<MaintenancePlan.ArchiveItem> items = new ArrayList<>();
        for (MemoryRecord record : stores.allCurrent()) {
            eligibility(record, asOf).ifPresent(items::add);
        }
        items.sort(Comparator.comparing(item -> item.memoryId().toString()));
        String fingerprint = policy.version() + "\n" + asOf + "\n" + items.stream()
                .map(item -> item.memoryId() + ":" + item.expectedRevision() + ":" + item.reason() + ":" + item.eligibleAt())
                .reduce("", (left, right) -> left + "\n" + right);
        return new MaintenancePlan("archive-" + sha256(fingerprint), policy.version(), asOf, items);
    }

    public LifecycleAssessment assess(UUID memoryId, Instant asOf) throws Exception {
        return assess(stores.require(Objects.requireNonNull(memoryId, "memoryId")),
                Objects.requireNonNull(asOf, "asOf"));
    }

    public ExecutionResult executeArchive(MaintenancePlan plan, MaintenanceConfirmation confirmation) throws Exception {
        Objects.requireNonNull(plan, "plan");
        if (!policy.version().equals(plan.policyVersion())) {
            throw new IllegalArgumentException("maintenance plan uses a different policy version");
        }
        requireConfirmation(plan.planId(), confirmation);
        ArrayList<AppliedAction> actions = new ArrayList<>();
        if (states != null) states.begin(plan.planId(), plan.actionCount(), clock.instant());
        try {
            for (MaintenancePlan.ArchiveItem item : plan.archiveItems()) {
                MemoryRecord current = stores.require(item.memoryId());
                if (current.status() == MemoryStatus.ARCHIVED) {
                    String key = "maintenance:archive:" + plan.planId() + ":" + item.memoryId();
                    boolean archivedByThisPlan = stores.history(current.id()).stream().anyMatch(event ->
                            event.idempotencyKey().equals(key)
                                    && confirmation.operator().equals(event.payload().path("operator").asText())
                                    && confirmation.reason().equals(event.payload().path("reason").asText()));
                    if (!archivedByThisPlan) {
                        throw new IllegalStateException("memory was archived by another operation: " + item.memoryId());
                    }
                    actions.add(new AppliedAction(item.memoryId(), current.revision(), true));
                } else {
                    if (current.status() != MemoryStatus.ACTIVE || current.revision() != item.expectedRevision()) {
                        throw new IllegalStateException("memory changed after dry-run: " + item.memoryId());
                    }
                    if (eligibility(current, plan.asOf()).isEmpty()) {
                        throw new IllegalStateException("memory is no longer eligible for archival: " + item.memoryId());
                    }
                    ObjectNode payload = lifecyclePayload(item.memoryId(), plan.planId(), item.expectedRevision(),
                            confirmation.operator(), confirmation.reason());
                    AppendResult result = stores.storeFor(current.scopeKey()).appendEvent(
                            "maintenance:archive:" + plan.planId() + ":" + item.memoryId(),
                            MemoryEventTypes.ARCHIVED, false, payload, clock.instant());
                    actions.add(new AppliedAction(item.memoryId(), item.expectedRevision() + 1, result.duplicate()));
                }
                if (states != null) states.checkpoint(plan.planId(), plan.actionCount(), actions.size(), clock.instant());
            }
            if (states != null) states.complete(plan.planId(), plan.actionCount(), clock.instant());
            return new ExecutionResult(plan.planId(), actions);
        } catch (Exception failure) {
            if (states != null) {
                try { states.fail(plan.planId(), plan.actionCount(), actions.size(), classify(failure), clock.instant()); }
                catch (Exception stateFailure) { failure.addSuppressed(stateFailure); }
            }
            throw failure;
        }
    }

    public RestoreResult restore(RestoreCommand command) throws Exception {
        Objects.requireNonNull(command, "command");
        if (!command.confirmed()) throw new IllegalArgumentException("explicit confirmation is required");
        MemoryRecord current = stores.require(command.memoryId());
        if (current.status() == MemoryStatus.ACTIVE) {
            boolean wasRestored = stores.history(current.id()).stream().anyMatch(event ->
                    event.idempotencyKey().equals("maintenance:restore:" + command.operationId())
                            && command.operator().equals(event.payload().path("operator").asText())
                            && command.reason().equals(event.payload().path("reason").asText())
                            && command.expectedRevision() == event.payload().path("expectedRevision").asLong());
            if (!wasRestored) throw new IllegalStateException("memory is not archived: " + current.id());
            return new RestoreResult(current.id(), current.revision(), true);
        }
        if (current.status() != MemoryStatus.ARCHIVED) {
            throw new IllegalStateException("only archived memory can be restored: " + current.id());
        }
        if (current.revision() != command.expectedRevision()) {
            throw new IllegalStateException("memory changed before restore: " + current.id());
        }
        ObjectNode payload = lifecyclePayload(current.id(), command.operationId(), command.expectedRevision(),
                command.operator(), command.reason());
        AppendResult appended = stores.storeFor(current.scopeKey()).appendEvent(
                "maintenance:restore:" + command.operationId(), MemoryEventTypes.ACTIVATED,
                false, payload, clock.instant());
        return new RestoreResult(current.id(), command.expectedRevision() + 1, appended.duplicate());
    }

    /** Produces a preservation manifest only; it never mutates memory records. */
    public MergePlan planMerge(Set<UUID> memoryIds) throws Exception {
        if (memoryIds == null || memoryIds.size() < 2) {
            throw new IllegalArgumentException("at least two memory ids are required");
        }
        List<MemoryRecord> records = memoryIds.stream().map(id -> {
            try { return stores.require(id); }
            catch (Exception failure) { throw new MergePlanningException(failure); }
        }).sorted(Comparator.comparing(record -> record.id().toString())).toList();
        if (records.stream().anyMatch(record -> record.status() != MemoryStatus.ACTIVE)) {
            throw new IllegalArgumentException("merge sources must be active");
        }
        MemoryRecord first = records.getFirst();
        if (records.stream().anyMatch(record -> record.type() != first.type()
                || record.scope() != first.scope() || !record.scopeKey().equals(first.scopeKey()))) {
            throw new IllegalArgumentException("merge sources must have the same scope and type");
        }
        LinkedHashSet<String> evidenceIds = new LinkedHashSet<>();
        records.stream().flatMap(record -> record.evidenceSet().stream())
                .map(EvidenceRef::evidenceId).sorted().forEach(evidenceIds::add);
        List<UUID> sourceIds = records.stream().map(MemoryRecord::id).toList();
        Map<UUID, Long> revisions = records.stream().collect(java.util.stream.Collectors.toMap(
                MemoryRecord::id, MemoryRecord::revision, (left, right) -> left, LinkedHashMap::new));
        String fingerprint = policy.version() + "\n" + first.type() + "\n" + revisions + "\n" + evidenceIds;
        return new MergePlan("merge-" + sha256(fingerprint), first.type(), sourceIds,
                List.copyOf(evidenceIds), revisions, true);
    }

    public MergeResult executeMerge(MergePlan plan, MergeCommand command) throws Exception {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(command, "command");
        if (!plan.executable()) throw new IllegalArgumentException("merge plan is not executable");
        if (!plan.planId().equals(command.planId())) {
            throw new IllegalArgumentException("merge command does not match plan");
        }
        if (!command.confirmed()) throw new IllegalArgumentException("explicit confirmation is required");
        List<MemoryRecord> sources = new ArrayList<>();
        for (UUID sourceId : plan.sourceMemoryIds()) sources.add(stores.require(sourceId));
        sources.sort(Comparator.comparing(record -> record.id().toString()));
        MemoryRecord first = sources.getFirst();
        for (MemoryRecord source : sources) {
            long expected = plan.expectedRevisions().get(source.id());
            boolean alreadyMerged = source.status() == MemoryStatus.SUPERSEDED
                    && stores.history(source.id()).stream().anyMatch(event ->
                    event.idempotencyKey().equals("maintenance:merge:" + plan.planId() + ":source:" + source.id()));
            if (!alreadyMerged && (source.status() != MemoryStatus.ACTIVE || source.revision() != expected)) {
                throw new IllegalStateException("merge source changed after dry-run: " + source.id());
            }
            if (source.type() != first.type() || source.scope() != first.scope()
                    || !source.scopeKey().equals(first.scopeKey())) {
                throw new IllegalStateException("merge source boundary changed after dry-run");
            }
        }
        UUID mergedId = UUID.nameUUIDFromBytes(("memory-merge:" + plan.planId()).getBytes(StandardCharsets.UTF_8));
        int plannedActions = sources.size() + 2;
        int completed = 0;
        if (states != null) states.begin(plan.planId(), plannedActions, clock.instant());
        try {
            MemoryRecord merged = stores.allCurrent().stream()
                    .filter(record -> record.id().equals(mergedId)).findFirst().orElse(null);
            if (merged == null) {
                merged = mergedRecord(mergedId, sources, command);
                stores.storeFor(first.scopeKey()).appendEvent(
                        "maintenance:merge:" + plan.planId() + ":created",
                        MemoryEventTypes.CANDIDATE_CREATED, false,
                        MemoryEventPayloads.created(merged), clock.instant());
            }
            completed++;
            if (states != null) states.checkpoint(plan.planId(), plannedActions, completed, clock.instant());
            merged = stores.require(mergedId);
            if (merged.status() == MemoryStatus.CANDIDATE) {
                stores.storeFor(first.scopeKey()).appendEvent(
                        "maintenance:merge:" + plan.planId() + ":activated",
                        MemoryEventTypes.ACTIVATED, false, MemoryEventPayloads.memory(mergedId), clock.instant());
            } else if (merged.status() != MemoryStatus.ACTIVE) {
                throw new IllegalStateException("merged memory is no longer active: " + mergedId);
            }
            completed++;
            if (states != null) states.checkpoint(plan.planId(), plannedActions, completed, clock.instant());
            for (MemoryRecord source : sources) {
                MemoryRecord current = stores.require(source.id());
                if (current.status() == MemoryStatus.ACTIVE) {
                    stores.storeFor(first.scopeKey()).appendEvent(
                            "maintenance:merge:" + plan.planId() + ":source:" + source.id(),
                            MemoryEventTypes.SUPERSEDED, false,
                            MemoryEventPayloads.memory(source.id()), clock.instant());
                } else if (current.status() != MemoryStatus.SUPERSEDED) {
                    throw new IllegalStateException("merge source entered an invalid state: " + source.id());
                }
                completed++;
                if (states != null) states.checkpoint(plan.planId(), plannedActions, completed, clock.instant());
            }
            if (states != null) states.complete(plan.planId(), plannedActions, clock.instant());
            return new MergeResult(plan.planId(), mergedId, plan.sourceMemoryIds(),
                    plan.retainedEvidenceIds(), stores.require(mergedId).revision());
        } catch (Exception failure) {
            if (states != null) {
                try { states.fail(plan.planId(), plannedActions, completed, classify(failure), clock.instant()); }
                catch (Exception stateFailure) { failure.addSuppressed(stateFailure); }
            }
            throw failure;
        }
    }

    private MemoryRecord mergedRecord(UUID id, List<MemoryRecord> sources, MergeCommand command) {
        LinkedHashMap<String, EvidenceRef> evidence = new LinkedHashMap<>();
        for (MemoryRecord source : sources) {
            for (EvidenceRef item : source.evidenceSet()) {
                EvidenceRef previous = evidence.putIfAbsent(item.evidenceId(), item);
                if (previous != null && !previous.equals(item)) {
                    throw new IllegalStateException("merge evidence id has conflicting values");
                }
            }
        }
        List<MemoryRelation> relations = sources.stream()
                .map(source -> new MemoryRelation(RelationType.SUPERSEDES, source.id())).toList();
        Instant now = clock.instant();
        double importance = sources.stream().mapToDouble(MemoryRecord::importance).max().orElse(.5);
        double confidence = sources.stream().mapToDouble(MemoryRecord::confidence).average().orElse(.5);
        Sensitivity sensitivity = sources.stream().map(MemoryRecord::sensitivity)
                .max(Comparator.comparingInt(Enum::ordinal)).orElse(Sensitivity.INTERNAL);
        Instant validFrom = sources.stream().map(MemoryRecord::validFrom).min(Instant::compareTo).orElse(now);
        Instant validUntil = sources.stream().anyMatch(source -> source.validUntil() == null) ? null
                : sources.stream().map(MemoryRecord::validUntil).max(Instant::compareTo).orElse(null);
        Map<String, String> metadata = Map.of("maintenancePlan", command.planId(),
                "mergeOperator", command.operator(), "mergeReason", command.reason(),
                "mergedSourceCount", Integer.toString(sources.size()));
        String title = required(command.title(), "title").strip();
        String content = required(command.content(), "content").strip();
        return new MemoryRecord(id, 1, sources.getFirst().scope(), sources.getFirst().scopeKey(),
                sources.getFirst().type(), MemoryStatus.CANDIDATE, title, content,
                title.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "), importance, confidence,
                validFrom, validUntil, now, now, null, 0, List.copyOf(evidence.values()), relations,
                sensitivity, sha256(content.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ")), metadata);
    }

    private java.util.Optional<MaintenancePlan.ArchiveItem> eligibility(MemoryRecord record, Instant asOf) {
        if (record.status() != MemoryStatus.ACTIVE || policy.isProtected(record)) return java.util.Optional.empty();
        LifecyclePolicy.TypeRule rule = policy.ruleFor(record.type());
        if (rule.archiveAtValidUntil() && record.validUntil() != null && !record.validUntil().isAfter(asOf)) {
            return java.util.Optional.of(new MaintenancePlan.ArchiveItem(record.id(), record.revision(), record.type(),
                    MaintenancePlan.ArchiveReason.VALIDITY_EXPIRED, record.validUntil()));
        }
        if (rule.inactiveAfter() == null) return java.util.Optional.empty();
        Instant lastUse = record.lastInjectedAt() == null ? record.updatedAt() : record.lastInjectedAt();
        Instant eligibleAt = lastUse.plus(rule.inactiveAfter());
        if (!eligibleAt.isAfter(asOf)) {
            return java.util.Optional.of(new MaintenancePlan.ArchiveItem(record.id(), record.revision(), record.type(),
                    MaintenancePlan.ArchiveReason.INACTIVITY_RETENTION_ELAPSED, eligibleAt));
        }
        LifecycleAssessment assessment = assess(record, asOf);
        if (rule.archiveBelowHealth() != null && assessment.health() <= rule.archiveBelowHealth()) {
            return java.util.Optional.of(new MaintenancePlan.ArchiveItem(record.id(), record.revision(), record.type(),
                    MaintenancePlan.ArchiveReason.LOW_HEALTH, asOf));
        }
        return java.util.Optional.empty();
    }

    private LifecycleAssessment assess(MemoryRecord record, Instant asOf) {
        LifecyclePolicy.TypeRule rule = policy.ruleFor(record.type());
        double base = (record.importance() + record.confidence()) / 2.0;
        long confirmations = parseNonNegative(record.metadata().get("verifiedFeedback"));
        base = Math.min(1.0, base + Math.min(0.20, confirmations * 0.05));
        boolean contradicted = record.relations().stream()
                .anyMatch(relation -> relation.type() == com.codepilot.memory.v2.api.RelationType.CONTRADICTS);
        if (contradicted) base *= 0.5;
        Instant anchor = record.lastInjectedAt() == null ? record.updatedAt() : record.lastInjectedAt();
        double ageSeconds = Math.max(0, Duration.between(anchor, asOf).toSeconds());
        double halfLifeSeconds = rule.decayHalfLife().toSeconds();
        double decay = Math.pow(0.5, ageSeconds / halfLifeSeconds);
        double health = base * decay;
        if (record.validUntil() != null && !record.validUntil().isAfter(asOf)) health = 0;
        return new LifecycleAssessment(record.id(), asOf, base, decay, health, policy.isProtected(record));
    }

    private static long parseNonNegative(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            long parsed = Long.parseLong(value);
            return Math.max(0, parsed);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static MaintenanceStateStore.FailureCode classify(Exception failure) {
        if (failure instanceof IllegalStateException) return MaintenanceStateStore.FailureCode.STALE_PLAN;
        if (failure instanceof java.io.IOException) return MaintenanceStateStore.FailureCode.STORE_UNAVAILABLE;
        if (failure instanceof IllegalArgumentException) return MaintenanceStateStore.FailureCode.INVALID_TRANSITION;
        return MaintenanceStateStore.FailureCode.INTERNAL;
    }

    private static void requireConfirmation(String planId, MaintenanceConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        if (!confirmation.confirmed()) throw new IllegalArgumentException("explicit confirmation is required");
        if (!planId.equals(confirmation.planId())) throw new IllegalArgumentException("confirmation does not match plan");
    }

    private static ObjectNode lifecyclePayload(UUID memoryId, String operationId, long expectedRevision,
                                               String operator, String reason) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("memoryId", memoryId.toString());
        payload.put("operationId", operationId);
        payload.put("expectedRevision", expectedRevision);
        payload.put("operator", required(operator, "operator"));
        payload.put("reason", required(reason, "reason"));
        return payload;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("cannot fingerprint maintenance plan", failure);
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    public record AppliedAction(UUID memoryId, long revision, boolean duplicate) { }
    public record ExecutionResult(String planId, List<AppliedAction> actions) {
        public ExecutionResult { actions = actions == null ? List.of() : List.copyOf(actions); }
    }
    public record RestoreCommand(String operationId, UUID memoryId, long expectedRevision,
                                 String operator, String reason, boolean confirmed) {
        public RestoreCommand {
            operationId = required(operationId, "operationId");
            if (memoryId == null) throw new IllegalArgumentException("memoryId is required");
            if (expectedRevision <= 0) throw new IllegalArgumentException("expectedRevision must be positive");
            operator = required(operator, "operator");
            reason = required(reason, "reason");
        }
    }
    public record RestoreResult(UUID memoryId, long revision, boolean duplicate) { }
    public record MergeCommand(String planId, String title, String content,
                               String operator, String reason, boolean confirmed) {
        public MergeCommand {
            planId = required(planId, "planId");
            title = required(title, "title");
            content = required(content, "content");
            operator = required(operator, "operator");
            reason = required(reason, "reason");
        }
    }
    public record MergeResult(String planId, UUID mergedMemoryId, List<UUID> sourceMemoryIds,
                              List<String> retainedEvidenceIds, long revision) {
        public MergeResult {
            planId = required(planId, "planId");
            if (mergedMemoryId == null) throw new IllegalArgumentException("mergedMemoryId is required");
            sourceMemoryIds = List.copyOf(sourceMemoryIds);
            retainedEvidenceIds = List.copyOf(retainedEvidenceIds);
            if (revision <= 0) throw new IllegalArgumentException("revision must be positive");
        }
    }

    private static final class MergePlanningException extends RuntimeException {
        private MergePlanningException(Exception cause) { super(cause); }
    }
}
