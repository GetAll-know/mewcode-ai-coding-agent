package com.codepilot.evolution.bridge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.atom.OutcomeSignals;
import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.evolution.candidate.CandidateStatus;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.evolution.candidate.SkillContribution;
import com.codepilot.memory.v2.outbox.ProcedureCandidate;
import com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery;
import com.codepilot.memory.v2.store.BoundedFileLock;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Skill-owned durable consumer for procedure candidates emitted by Memory V2. */
public final class MemoryProcedureCandidateBridge implements ProcedureCandidateDelivery {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String BRIDGE_VERSION = "memory-procedure-bridge-v1";

    private final SkillEvolutionConfig config;
    private final AtomStore atoms;
    private final CandidateStore candidates;
    private final Path governancePath;
    private final Path lockPath;
    private final Clock clock;
    private final Set<String> governanceEventIds = new LinkedHashSet<>();

    public MemoryProcedureCandidateBridge(SkillEvolutionConfig config, AtomStore atoms,
                                          CandidateStore candidates, Path governancePath) throws Exception {
        this(config, atoms, candidates, governancePath, Clock.systemUTC());
    }

    MemoryProcedureCandidateBridge(SkillEvolutionConfig config, AtomStore atoms,
                                   CandidateStore candidates, Path governancePath,
                                   Clock clock) throws Exception {
        this.config = Objects.requireNonNull(config, "config");
        this.atoms = Objects.requireNonNull(atoms, "atoms");
        this.candidates = Objects.requireNonNull(candidates, "candidates");
        this.governancePath = Objects.requireNonNull(governancePath, "governancePath")
                .toAbsolutePath().normalize();
        this.lockPath = this.governancePath.resolveSibling(
                this.governancePath.getFileName() + ".lock");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (this.governancePath.getParent() != null) {
            Files.createDirectories(this.governancePath.getParent());
        }
        withGovernanceLock(() -> { reloadGovernance(); return null; });
    }

    @Override
    public boolean deliveryEnabled() {
        return config.enabled() && !config.optedOut();
    }

    @Override
    public String persist(ProcedureCandidate candidate, String idempotencyKey) throws Exception {
        requireEnabled();
        Objects.requireNonNull(candidate, "candidate");
        if (!candidate.idempotencyKey().equals(idempotencyKey)) {
            throw new IllegalArgumentException("procedure candidate idempotency key mismatch");
        }
        String digest = digest(idempotencyKey);
        String atomId = "memory-procedure-" + digest;
        long start = candidate.evidenceEventSequences().stream().mapToLong(Long::longValue).min().orElseThrow();
        long maximum = candidate.evidenceEventSequences().stream().mapToLong(Long::longValue).max().orElseThrow();
        if (maximum == Long.MAX_VALUE) throw new IllegalArgumentException("evidence sequence is too large");
        var atom = new TrajectoryAtom(atomId, candidate.sessionId(), start, maximum + 1,
                candidate.procedureClaim(), summary(candidate),
                List.of("memory-procedure", "scope-" + digest(candidate.scopeKey()),
                        "extractor-" + digest(candidate.extractorVersion()),
                        "evidence-" + digest(candidate.evidenceHash())),
                List.of(), OutcomeSignals.success(), candidate.evidenceEventSequences());
        atoms.append(atom);

        int score = Math.min(10, Math.max(config.newSkillScoreThreshold(), 8));
        CandidateStatus status = score >= config.candidatePromotionThreshold()
                ? CandidateStatus.READY_FOR_REVIEW : CandidateStatus.BABY;
        var contribution = new SkillContribution(atomId, candidate.procedureClaim(), score,
                "accepted from Memory V2 durable procedure outbox");
        var skillCandidate = new SkillCandidate("memory-candidate-" + digest,
                "memory-procedure-" + digest.substring(0, 12), summary(candidate), status,
                score, List.of(contribution));
        SkillCandidate persisted = candidates.saveIfAtomAbsent(skillCandidate, atomId);
        String receipt = "skill-evolution:" + BRIDGE_VERSION + ":" + digest;
        appendGovernanceOnce(new GovernanceEvent("received:" + digest, "RECEIVED",
                digest, receipt, atomId, persisted.id(), candidate.sessionId(),
                persisted.contributions().size(), false, "", "", clock.millis()));
        return receipt;
    }

    @Override
    public String retractSource(ProcedureCandidate candidate, String consumerReceipt,
                                String actor, String reason) throws Exception {
        Objects.requireNonNull(candidate, "candidate");
        String digest = digest(candidate.idempotencyKey());
        String expectedReceipt = "skill-evolution:" + BRIDGE_VERSION + ":" + digest;
        if (!expectedReceipt.equals(consumerReceipt)) {
            throw new IllegalArgumentException("consumer receipt does not belong to procedure candidate");
        }
        String atomId = "memory-procedure-" + digest;
        CandidateStore.SourceRemoval removal = candidates.removeAtomEvidence(
                atomId, config.candidatePromotionThreshold());
        String candidateId = "memory-candidate-" + digest;
        SkillCandidate remainingCandidate = candidates.get(candidateId);
        int remainingContributions = remainingCandidate == null
                ? removal.remainingContributions() : remainingCandidate.contributions().size();
        boolean independentEvidenceRetained = remainingCandidate != null
                && !remainingCandidate.contributions().isEmpty();
        String eventId = "source-deleted:" + digest + ":" + digest(candidate.sessionId());
        String receipt = "skill-evolution:source-retracted:" + digest(eventId);
        appendGovernanceOnce(new GovernanceEvent(eventId, "SOURCE_DELETED", digest,
                receipt, atomId, candidateId, candidate.sessionId(),
                remainingContributions, independentEvidenceRetained,
                digest(actor == null ? "" : actor), digest(reason == null ? "" : reason), clock.millis()));
        return receipt;
    }

    public List<GovernanceEvent> governanceEvents() throws Exception {
        return withGovernanceLock(() -> {
            if (!Files.isRegularFile(governancePath)) return List.of();
            return Files.readAllLines(governancePath, StandardCharsets.UTF_8).stream()
                    .filter(line -> !line.isBlank()).map(line -> {
                        try { return MAPPER.readValue(line, GovernanceEvent.class); }
                        catch (Exception failure) { throw new IllegalStateException("invalid bridge governance event", failure); }
                    }).toList();
        });
    }

    private void requireEnabled() {
        if (!config.enabled()) throw new IllegalStateException("Skill Evolution is disabled");
        if (config.optedOut()) throw new IllegalStateException("automatic Skill learning is opted out");
    }

    private void appendGovernanceOnce(GovernanceEvent event) throws Exception {
        withGovernanceLock(() -> {
            reloadGovernance();
            if (governanceEventIds.contains(event.eventId())) return null;
            if (governancePath.getParent() != null) Files.createDirectories(governancePath.getParent());
            byte[] bytes = (MAPPER.writeValueAsString(event) + System.lineSeparator())
                    .getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(governancePath, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            governanceEventIds.add(event.eventId());
            return null;
        });
    }

    private void reloadGovernance() throws Exception {
        governanceEventIds.clear();
        if (!Files.isRegularFile(governancePath)) return;
        for (String line : Files.readAllLines(governancePath, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) governanceEventIds.add(
                    MAPPER.readValue(line, GovernanceEvent.class).eventId());
        }
    }

    private <T> T withGovernanceLock(BoundedFileLock.CheckedSupplier<T> operation) throws Exception {
        return BoundedFileLock.execute(lockPath, Duration.ofSeconds(5), operation);
    }

    private static String summary(ProcedureCandidate candidate) {
        return candidate.procedureClaim() + "\nApplicability: " + candidate.applicability()
                + "\nFailure boundary: " + candidate.failureBoundary();
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    public record GovernanceEvent(String eventId, String type, String idempotencyKeyHash,
                                  String receipt, String atomId, String candidateId,
                                  String sessionId, int remainingContributions,
                                  boolean independentEvidenceRetained, String actorHash,
                                  String reasonHash, long timestampMillis) { }
}
