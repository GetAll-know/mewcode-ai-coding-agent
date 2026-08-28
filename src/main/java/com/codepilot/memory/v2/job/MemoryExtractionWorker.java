package com.codepilot.memory.v2.job;

import com.codepilot.memory.v2.extraction.AdmissionContext;
import com.codepilot.memory.v2.extraction.AdmissionContextResolver;
import com.codepilot.memory.v2.extraction.AdmissionDecision;
import com.codepilot.memory.v2.extraction.CandidateBatch;
import com.codepilot.memory.v2.extraction.CandidateDispositionSink;
import com.codepilot.memory.v2.extraction.CandidateJsonParser;
import com.codepilot.memory.v2.extraction.CandidateValidationException;
import com.codepilot.memory.v2.extraction.CandidateValidator;
import com.codepilot.memory.v2.extraction.MemoryAdmissionPolicy;
import com.codepilot.memory.v2.extraction.MemoryExtractor;
import com.codepilot.memory.v2.extraction.SanitizedTrajectory;
import com.codepilot.memory.v2.extraction.ValidatedCandidate;

import java.time.Duration;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

/** One-at-a-time durable worker. Scheduling and model implementation remain plugin concerns. */
public final class MemoryExtractionWorker {
    private final MemoryExtractionJobStore jobs;
    private final SessionTombstoneChecker tombstones;
    private final SanitizedTrajectoryLoader trajectories;
    private final MemoryExtractor extractor;
    private final CandidateJsonParser parser;
    private final CandidateValidator validator;
    private final MemoryAdmissionPolicy policy;
    private final AdmissionContextResolver contexts;
    private final CandidateDispositionSink sink;
    private final SessionCommitGate commitGate;
    private final Duration lease;
    private final Duration retryBackoff;

    public MemoryExtractionWorker(
            MemoryExtractionJobStore jobs,
            SessionTombstoneChecker tombstones,
            SanitizedTrajectoryLoader trajectories,
            MemoryExtractor extractor,
            CandidateJsonParser parser,
            CandidateValidator validator,
            MemoryAdmissionPolicy policy,
            AdmissionContextResolver contexts,
            CandidateDispositionSink sink,
            SessionCommitGate commitGate,
            Duration lease,
            Duration retryBackoff) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.tombstones = Objects.requireNonNull(tombstones, "tombstones");
        this.trajectories = Objects.requireNonNull(trajectories, "trajectories");
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        this.parser = Objects.requireNonNull(parser, "parser");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.commitGate = Objects.requireNonNull(commitGate, "commitGate");
        this.lease = positive(lease, "lease");
        if (retryBackoff == null || retryBackoff.isNegative()) {
            throw new IllegalArgumentException("retryBackoff must be non-negative");
        }
        this.retryBackoff = retryBackoff;
    }

    /** Processes at most one task and returns its latest durable state. */
    public Optional<ExtractionJob> processNext() throws Exception {
        Optional<ExtractionJob> claimed = jobs.claim(lease, tombstones);
        if (claimed.isEmpty()) return Optional.empty();
        ExtractionJob job = claimed.get();
        try {
            SanitizedTrajectory trajectory = trajectories.load(job);
            verifyTrajectory(job, trajectory);
            CandidateBatch batch = parser.parse(extractor.extract(trajectory));
            if (!job.metadata().extractorVersion().equals(batch.extractorVersion())) {
                throw new CandidateValidationException("extractor-version", "extractor version does not match the task");
            }
            List<ValidatedCandidate> candidates = validator.validate(
                    batch, job.sessionId(), trajectory.evidenceAuthorities());
            List<ResolvedCandidate> resolved = new ArrayList<>();
            for (ValidatedCandidate candidate : candidates) {
                AdmissionContext context = contexts.resolve(candidate);
                resolved.add(new ResolvedCandidate(candidate, policy.decide(candidate, context)));
            }
            // Extraction may be slow; revalidate ownership and restore the full lease before any write.
            job = jobs.renewLease(job.id(), job.leaseToken(), lease);
            jobs.recordValidation(job.id(), job.leaseToken(), "valid:" + resolved.size());
            new ExtractionCommitCoordinator(jobs).commit(job, commitGate, commitSequence -> {
                for (ResolvedCandidate candidate : resolved) {
                    sink.apply(candidate.candidate(), candidate.decision(), commitSequence);
                }
            });
            return jobs.findByIdempotencyKey(job.idempotencyKey());
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            Optional<ExtractionJob> latest = jobs.findByIdempotencyKey(job.idempotencyKey());
            if (latest.isPresent() && (latest.get().status() == ExtractionJobStatus.CANCELLED
                    || latest.get().status() == ExtractionJobStatus.SKIPPED
                    || latest.get().status() == ExtractionJobStatus.SUCCEEDED)) {
                return latest;
            }
            return Optional.of(handleFailure(job, failure));
        }
    }

    private ExtractionJob handleFailure(ExtractionJob job, Throwable failure) throws Exception {
        if (failure instanceof SessionDeletedException) return jobs.skip(job.id(), job.leaseToken(), "session-deleted");
        String errorCode = lowSensitivityCode(failure);
        if (failure instanceof CandidateValidationException validation) {
            jobs.recordValidation(job.id(), job.leaseToken(), "rejected:" + validation.code());
        }
        return switch (ExtractionFailureClassifier.classify(failure)) {
            case PERMANENT -> jobs.failPermanent(job.id(), job.leaseToken(), errorCode);
            case RETRYABLE -> jobs.failRetryable(job.id(), job.leaseToken(), errorCode, retryBackoff);
            case CANCELLED -> jobs.skip(job.id(), job.leaseToken(), "cancelled");
        };
    }

    private static void verifyTrajectory(ExtractionJob job, SanitizedTrajectory trajectory)
            throws CandidateValidationException {
        if (!job.sessionId().equals(trajectory.sessionId())) {
            throw new CandidateValidationException("trajectory-session", "trajectory belongs to another session");
        }
        if (!job.metadata().redactionRuleVersion().equals(trajectory.redactionRuleVersion())) {
            throw new CandidateValidationException("redaction-version", "trajectory redaction version does not match the task");
        }
    }

    private static String lowSensitivityCode(Throwable failure) {
        if (failure instanceof CandidateValidationException validation) return validation.code();
        if (failure instanceof InterruptedException || failure instanceof CancellationException) return "cancelled";
        if (failure instanceof TimeoutException || failure instanceof SocketTimeoutException) return "timeout";
        if (failure instanceof SecurityException) return "security-rejected";
        if (failure instanceof IllegalArgumentException) return "invalid-input";
        return "transient-extraction-failure";
    }

    private static Duration positive(Duration duration, String field) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return duration;
    }

    private record ResolvedCandidate(ValidatedCandidate candidate, AdmissionDecision decision) { }
}
