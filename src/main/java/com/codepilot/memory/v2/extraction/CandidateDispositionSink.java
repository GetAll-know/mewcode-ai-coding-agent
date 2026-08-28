package com.codepilot.memory.v2.extraction;

/** Applies a policy outcome idempotently under the extraction commit gate. */
@FunctionalInterface
public interface CandidateDispositionSink {
    void apply(ValidatedCandidate candidate, AdmissionDecision decision, long commitSequence) throws Exception;
}
