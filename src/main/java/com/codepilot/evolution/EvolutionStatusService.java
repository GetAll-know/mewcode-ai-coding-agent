package com.codepilot.evolution;

import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.candidate.CandidateStatus;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.job.EvolutionJobStatus;
import com.codepilot.evolution.job.EvolutionJobStore;
import com.codepilot.evolution.job.DistillationJobStore;
import com.codepilot.evolution.job.DistillationJobStatus;

public final class EvolutionStatusService {
    private final SkillEvolutionConfig config;
    private final AtomStore atoms;
    private final CandidateStore candidates;
    private final EvolutionJobStore jobs;
    private final DistillationJobStore distillationJobs;
    private final com.codepilot.evolution.job.DistillationWorkerControl workerControl;
    private final String configSource;
    private final String configFingerprint;
    public EvolutionStatusService(SkillEvolutionConfig config, AtomStore atoms, CandidateStore candidates) {
        this(config, atoms, candidates, (EvolutionJobStore) null);
    }
    public EvolutionStatusService(SkillEvolutionConfig config, AtomStore atoms,
                                  CandidateStore candidates, EvolutionJobStore jobs) {
        this.config = config; this.atoms = atoms; this.candidates = candidates; this.jobs = jobs;
        this.distillationJobs = null;
        this.workerControl = null; this.configSource = "unknown"; this.configFingerprint = "";
    }
    public EvolutionStatusService(SkillEvolutionConfig config, AtomStore atoms,
                                  CandidateStore candidates, DistillationJobStore jobs) {
        this.config=config; this.atoms=atoms; this.candidates=candidates;
        this.jobs=null; this.distillationJobs=jobs;
        this.workerControl = null; this.configSource = "unknown"; this.configFingerprint = "";
    }
    public EvolutionStatusService(SkillEvolutionConfig config, AtomStore atoms,
                                  CandidateStore candidates, DistillationJobStore jobs,
                                  com.codepilot.evolution.job.DistillationWorkerControl workerControl,
                                  String configSource, String configFingerprint) {
        this.config=config; this.atoms=atoms; this.candidates=candidates;
        this.jobs=null; this.distillationJobs=jobs; this.workerControl=workerControl;
        this.configSource=configSource == null ? "unknown" : configSource;
        this.configFingerprint=configFingerprint == null ? "" : configFingerprint;
    }
    public Status status() {
        var all = candidates.list();
        long ready = all.stream().filter(c -> c.status() == CandidateStatus.READY_FOR_REVIEW).count();
        long failed = all.stream().filter(c -> c.status() == CandidateStatus.REJECTED).count();
        var jobStates = jobs == null ? java.util.List.<com.codepilot.evolution.job.EvolutionJobSnapshot>of() : jobs.statuses();
        int retrying = (int) jobStates.stream().filter(j -> j.status() == EvolutionJobStatus.RETRY_WAIT).count();
        var failures = jobStates.stream().filter(j -> j.status() == EvolutionJobStatus.FAILED)
                .map(j -> j.id() + ":" + sanitize(j.error())).toList();
        if (distillationJobs != null) {
            var durable = distillationJobs.statuses();
            retrying = (int) durable.stream().filter(j -> j.status() == DistillationJobStatus.RETRY_WAIT).count();
            failures = durable.stream().filter(j -> j.status() == DistillationJobStatus.DEAD_LETTER)
                    .map(j -> j.id() + ":" + sanitize(j.error())).toList();
            return new Status(config.enabled(), config.autoGenerate(), config.autoCanary(),
                    atoms.list().size(), all.size(), (int)ready, (int)failed,
                    durable.size(), retrying, failures, workerHealth(), configSource, configFingerprint);
        }
        return new Status(config.enabled(), config.autoGenerate(), config.autoCanary(),
                atoms.list().size(), all.size(), (int) ready, (int) failed,
                jobStates.size(), retrying, failures, workerHealth(), configSource, configFingerprint);
    }
    public SkillEvolutionConfig config() { return config; }
    private static String sanitize(String value) {
        return new com.codepilot.evolution.trajectory.SecretRedactor().redact(value).text();
    }
    public java.util.List<String> deadLetterJobIds() {
        if (distillationJobs == null) return java.util.List.of();
        return distillationJobs.statuses().stream()
                .filter(job -> job.status() == DistillationJobStatus.DEAD_LETTER)
                .map(com.codepilot.evolution.job.DistillationJob::id).toList();
    }
    public void retryDeadLetter(String id) throws Exception {
        if (distillationJobs == null) throw new IllegalStateException("durable distillation queue is unavailable");
        distillationJobs.retryNow(id);
    }
    public void pauseWorkers() {
        if (workerControl == null) throw new IllegalStateException("distillation worker control is unavailable");
        workerControl.pause();
    }
    public void resumeWorkers() {
        if (workerControl == null) throw new IllegalStateException("distillation worker control is unavailable");
        workerControl.resume();
    }
    private com.codepilot.evolution.job.DistillationWorkerControl.Health workerHealth() {
        return workerControl == null
                ? new com.codepilot.evolution.job.DistillationWorkerControl(config.enabled(), config.workerCount()).health()
                : workerControl.health();
    }
    public record Status(boolean enabled, boolean autoGenerate, boolean autoCanary,
                         int atoms, int candidates, int readyForReview, int rejected,
                         int jobs, int retryingJobs, java.util.List<String> failureReasons,
                         com.codepilot.evolution.job.DistillationWorkerControl.Health worker,
                         String configSource, String configFingerprint) { }
}
