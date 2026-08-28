package com.codepilot.memory.v2.job;

import java.util.Objects;

/** Couples the mandatory second tombstone check to the memory append callback. */
public final class ExtractionCommitCoordinator {
    private final MemoryExtractionJobStore jobs;

    public ExtractionCommitCoordinator(MemoryExtractionJobStore jobs) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
    }

    public long commit(ExtractionJob claimedJob, SessionCommitGate gate, SessionCommitGate.MemoryAppend append) throws Exception {
        ExtractionJob job = jobs.requireRunning(claimedJob.id(), claimedJob.leaseToken());
        long commitSequence = gate.commitIfActive(job.sessionId(), append);
        if (commitSequence <= 0) throw new IllegalStateException("commit gate must return a positive commit sequence");
        jobs.complete(job.id(), job.leaseToken(), commitSequence);
        return commitSequence;
    }
}
