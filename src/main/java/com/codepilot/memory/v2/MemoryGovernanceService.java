package com.codepilot.memory.v2;

import com.codepilot.memory.v2.governance.SessionDeletionCoordinator;
import com.codepilot.memory.v2.governance.SessionTombstoneStore;
import com.codepilot.memory.v2.job.MemoryExtractionJobStore;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;

import java.util.ArrayList;
import java.util.List;

/** Tombstone-first deletion propagation across jobs, evidence, index projection and Skill Outbox. */
public final class MemoryGovernanceService {
    private final ScopedMemoryStore stores;
    private final SessionTombstoneStore tombstones;
    private final MemoryExtractionJobStore jobs;
    private final PersistentSkillOutbox outbox;

    public MemoryGovernanceService(ScopedMemoryStore stores, SessionTombstoneStore tombstones,
                                   MemoryExtractionJobStore jobs, PersistentSkillOutbox outbox) {
        this.stores = java.util.Objects.requireNonNull(stores);
        this.tombstones = java.util.Objects.requireNonNull(tombstones);
        this.jobs = java.util.Objects.requireNonNull(jobs);
        this.outbox = java.util.Objects.requireNonNull(outbox);
    }

    public synchronized Result deleteSession(String sessionId, String actor,
                                             String reason, boolean confirmed) throws Exception {
        if (!confirmed) throw new IllegalArgumentException("Session deletion requires explicit confirmation");
        long commitSequence = 0;
        for (var store : stores.scopeStores()) commitSequence = Math.max(commitSequence, store.lastSequence());
        var tombstone = tombstones.markDeleted(sessionId, actor, reason, commitSequence);
        int cancelledJobs = jobs.cancelSession(sessionId, "session-deleted");
        var removedEvidence = new ArrayList<String>();
        for (var store : stores.scopeStores()) {
            removedEvidence.addAll(new SessionDeletionCoordinator(tombstones, store)
                    .delete(sessionId, actor, reason).removedEvidenceIds());
        }
        var outboxResult = outbox.retractSession(sessionId);
        return new Result(tombstone.tombstoneId(), cancelledJobs, removedEvidence,
                outboxResult.retracted().size(), outboxResult.delivered().size());
    }

    public record Result(String tombstoneId, int cancelledJobs,
                         List<String> removedEvidenceIds, int retractedOutboxItems,
                         int deliveredOutboxItems) {
        public Result { removedEvidenceIds = List.copyOf(removedEvidenceIds); }
    }
}
