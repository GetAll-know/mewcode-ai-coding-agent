package com.codepilot.memory.v2.outbox;

/**
 * Skill-side boundary. Implementations must persist by idempotencyKey before returning a receipt.
 */
@FunctionalInterface
public interface ProcedureCandidateDelivery {
    String persist(ProcedureCandidate candidate, String idempotencyKey) throws Exception;

    default boolean deliveryEnabled() {
        return true;
    }

    /**
     * Propagates deletion of the candidate's originating Session after it was delivered.
     * Implementations must make this operation idempotent and persist a governance decision.
     */
    default String retractSource(ProcedureCandidate candidate, String consumerReceipt,
                                 String actor, String reason) throws Exception {
        throw new UnsupportedOperationException("source retraction is not supported");
    }
}
