package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.MemoryType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies deterministic limits and verifies evidence against host-owned trajectory metadata. */
public final class CandidateValidator {
    public record Limits(int maxCandidates, int maxTitleCharacters, int maxClaimCharacters, int maxClaimTokens) {
        public Limits {
            if (maxCandidates <= 0 || maxTitleCharacters <= 0 || maxClaimCharacters <= 0 || maxClaimTokens <= 0) {
                throw new IllegalArgumentException("all candidate limits must be positive");
            }
        }

        public static Limits defaults() {
            return new Limits(64, 160, 2_000, 600);
        }
    }

    private final Limits limits;
    private final ClaimTokenCounter tokenCounter;

    public CandidateValidator() {
        this(Limits.defaults(), ClaimTokenCounter.conservative());
    }

    public CandidateValidator(Limits limits, ClaimTokenCounter tokenCounter) {
        this.limits = java.util.Objects.requireNonNull(limits, "limits");
        this.tokenCounter = java.util.Objects.requireNonNull(tokenCounter, "tokenCounter");
    }

    public List<ValidatedCandidate> validate(
            CandidateBatch batch,
            String expectedSessionId,
            Map<Long, EvidenceAuthority> trajectoryEvidence) throws CandidateValidationException {
        if (!CandidateBatch.CURRENT_SCHEMA_VERSION.equals(batch.schemaVersion())) {
            throw error("schema-version", "unsupported candidate schema version");
        }
        if (!batch.sessionId().equals(expectedSessionId)) {
            throw error("session-mismatch", "candidate batch session does not match the extraction task");
        }
        if (batch.sessionId().length() > 256 || batch.extractorVersion().length() > 128) {
            throw error("metadata-limit", "candidate batch metadata exceeds the configured limit");
        }
        if (batch.candidates().size() > limits.maxCandidates()) {
            throw error("candidate-limit", "candidate count exceeds the configured limit");
        }
        Map<Long, EvidenceAuthority> evidence = trajectoryEvidence == null ? Map.of() : Map.copyOf(trajectoryEvidence);
        Set<String> temporaryIds = new HashSet<>();
        java.util.ArrayList<ValidatedCandidate> validated = new java.util.ArrayList<>();
        for (MemoryCandidate candidate : batch.candidates()) {
            if (candidate.temporaryId().length() > 128) throw error("temporary-id-limit", "temporaryId is too long");
            if (!temporaryIds.add(candidate.temporaryId())) throw error("duplicate-temporary-id", "temporaryId must be unique");
            if (candidate.title().length() > limits.maxTitleCharacters()) throw error("title-limit", "candidate title is too long");
            if (candidate.atomicClaim().length() > limits.maxClaimCharacters()) throw error("claim-character-limit", "candidate claim is too long");
            if (tokenCounter.count(candidate.atomicClaim()) > limits.maxClaimTokens()) throw error("claim-token-limit", "candidate claim exceeds the token limit");
            if (!looksAtomic(candidate.atomicClaim())) throw error("claim-not-atomic", "candidate claim appears to contain multiple claims");
            rejectSensitiveModelOutput(candidate.title());
            rejectSensitiveModelOutput(candidate.atomicClaim());
            if (candidate.evidenceEventSeqs().size() > 64) {
                throw error("evidence-limit", "candidate references too many evidence events");
            }
            Map<Long, EvidenceAuthority> authorities = new HashMap<>();
            Set<Long> uniqueSequences = new HashSet<>();
            for (long sequence : candidate.evidenceEventSeqs()) {
                if (!uniqueSequences.add(sequence)) throw error("duplicate-evidence", "evidence sequences must be unique");
                EvidenceAuthority authority = evidence.get(sequence);
                if (authority == null) throw error("evidence-not-found", "candidate references an event outside the sanitized trajectory");
                authorities.put(sequence, authority);
            }
            boolean hasUserEvidence = authorities.containsValue(EvidenceAuthority.USER);
            if (requiresUserEvidence(candidate.proposedType()) && !hasUserEvidence) {
                throw error("evidence-authority", "candidate type requires user-authored evidence");
            }
            validated.add(new ValidatedCandidate(expectedSessionId, candidate, authorities, hasUserEvidence));
        }
        return List.copyOf(validated);
    }

    private static boolean requiresUserEvidence(MemoryType type) {
        return type == MemoryType.PREFERENCE || type == MemoryType.CONSTRAINT || type == MemoryType.FEEDBACK;
    }

    private static boolean looksAtomic(String claim) {
        int sentenceStops = 0;
        for (int index = 0; index < claim.length(); index++) {
            char value = claim.charAt(index);
            if (value == '\n' || value == ';' || value == '；') return false;
            if (value == '.' || value == '。' || value == '!' || value == '！' || value == '?' || value == '？') {
                sentenceStops++;
            }
        }
        return sentenceStops <= 1;
    }

    private static void rejectSensitiveModelOutput(String value) throws CandidateValidationException {
        if (value.contains("[REDACTED]") || com.codepilot.security.SensitiveText.redact(value).hitCount() > 0) {
            throw error("sensitive-output", "candidate contains sensitive or redacted content");
        }
    }

    private static CandidateValidationException error(String code, String message) {
        return new CandidateValidationException(code, message);
    }
}
