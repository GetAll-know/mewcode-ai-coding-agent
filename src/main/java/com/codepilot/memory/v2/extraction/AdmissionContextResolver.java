package com.codepilot.memory.v2.extraction;

/** Resolves host-owned security, provenance and project facts for one candidate. */
@FunctionalInterface
public interface AdmissionContextResolver {
    AdmissionContext resolve(ValidatedCandidate candidate) throws Exception;
}
