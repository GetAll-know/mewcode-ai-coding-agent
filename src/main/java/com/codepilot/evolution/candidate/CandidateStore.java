package com.codepilot.evolution.candidate;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Append-only candidate and routing decision store; latest candidate event wins. */
public final class CandidateStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final java.util.concurrent.ConcurrentMap<Path, java.util.concurrent.locks.ReentrantLock> LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Path candidatesPath;
    private final Path decisionsPath;
    private final Map<String, SkillCandidate> candidates = new LinkedHashMap<>();
    private final java.util.concurrent.locks.ReentrantLock processLock;

    public CandidateStore(Path directory) throws Exception {
        this.candidatesPath = directory.resolve("candidates.jsonl");
        this.decisionsPath = directory.resolve("routing-decisions.jsonl");
        this.processLock = LOCKS.computeIfAbsent(directory.toAbsolutePath().normalize(),
                ignored -> new java.util.concurrent.locks.ReentrantLock());
        reload();
    }

    private void reload() throws Exception {
        candidates.clear();
        if (Files.isRegularFile(candidatesPath)) {
            for (String line : Files.readAllLines(candidatesPath)) if (!line.isBlank()) {
                SkillCandidate candidate = MAPPER.readValue(line, SkillCandidate.class);
                candidates.put(candidate.id(), candidate);
            }
        }
    }

    public synchronized void save(SkillCandidate candidate) throws Exception {
        processLock.lock();
        try {
        if (candidatesPath.getParent() != null) Files.createDirectories(candidatesPath.getParent());
        Files.writeString(candidatesPath, MAPPER.writeValueAsString(candidate) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        candidates.put(candidate.id(), candidate);
        } finally { processLock.unlock(); }
    }

    public synchronized void recordDecision(CandidateRoutingDecision decision) throws Exception {
        processLock.lock();
        try {
        if (decisionsPath.getParent() != null) Files.createDirectories(decisionsPath.getParent());
        Files.writeString(decisionsPath, MAPPER.writeValueAsString(decision) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } finally { processLock.unlock(); }
    }

    public synchronized List<SkillCandidate> list() { return List.copyOf(candidates.values()); }
    public synchronized SkillCandidate get(String id) { return candidates.get(id); }
    public synchronized boolean containsAtom(String atomId) {
        return candidates.values().stream().flatMap(candidate -> candidate.contributions().stream())
                .anyMatch(contribution -> contribution.atomId().equals(atomId));
    }

    /** Persists a bridge candidate once, using its source atom as the idempotency boundary. */
    public SkillCandidate saveIfAtomAbsent(SkillCandidate candidate, String atomId) throws Exception {
        return transaction(() -> {
            SkillCandidate existing = candidates.values().stream()
                    .filter(value -> value.contributions().stream()
                            .anyMatch(contribution -> contribution.atomId().equals(atomId)))
                    .findFirst().orElse(null);
            if (existing != null) return existing;
            SkillCandidate sameId = candidates.get(candidate.id());
            if (sameId != null && !sameId.equals(candidate)) {
                throw new IllegalStateException("candidate id collision: " + candidate.id());
            }
            save(candidate);
            return candidate;
        });
    }

    /** Removes only one source contribution; independent evidence is retained. */
    public SourceRemoval removeAtomEvidence(String atomId, int promotionThreshold) throws Exception {
        if (atomId == null || atomId.isBlank()) throw new IllegalArgumentException("atom id is required");
        if (promotionThreshold < 0) throw new IllegalArgumentException("promotion threshold must be non-negative");
        return transaction(() -> {
            SkillCandidate matched = candidates.values().stream()
                    .filter(value -> value.contributions().stream()
                            .anyMatch(contribution -> contribution.atomId().equals(atomId)))
                    .findFirst().orElse(null);
            if (matched == null) return new SourceRemoval("", 0, false, false);
            List<SkillContribution> remaining = matched.contributions().stream()
                    .filter(contribution -> !contribution.atomId().equals(atomId)).toList();
            int score = remaining.stream().mapToInt(SkillContribution::score).sum();
            CandidateStatus status;
            if (matched.status() == CandidateStatus.PROMOTED) status = CandidateStatus.PROMOTED;
            else if (remaining.isEmpty()) status = CandidateStatus.REJECTED;
            else status = score >= promotionThreshold
                    ? CandidateStatus.READY_FOR_REVIEW : CandidateStatus.BABY;
            save(new SkillCandidate(matched.id(), matched.name(), matched.description(),
                    status, score, remaining));
            recordDecision(new CandidateRoutingDecision(atomId, List.of(matched.id()), matched.id(),
                    0, "source Session deleted; matching contribution removed"));
            return new SourceRemoval(matched.id(), remaining.size(), true, !remaining.isEmpty());
        });
    }

    public <T> T transaction(CheckedSupplier<T> action) throws Exception {
        processLock.lock();
        try {
            synchronized (this) { reload(); }
            return action.get();
        } finally { processLock.unlock(); }
    }

    @FunctionalInterface public interface CheckedSupplier<T> { T get() throws Exception; }

    public record SourceRemoval(String candidateId, int remainingContributions,
                                boolean sourceRemoved, boolean independentEvidenceRetained) { }
}
