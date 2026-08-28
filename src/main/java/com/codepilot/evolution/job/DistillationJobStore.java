package com.codepilot.evolution.job;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.*;

/** File-backed, at-least-once queue with idempotent creation and expiring leases. */
public final class DistillationJobStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path path;
    private final Clock clock;
    private final AppendOperation appendOperation;
    private final Map<String, DistillationJob> jobs = new LinkedHashMap<>();
    private final Map<String, String> byKey = new HashMap<>();

    public DistillationJobStore(Path path) throws Exception {
        this(path, Clock.systemUTC(), DistillationJobStore::appendFile);
    }
    public DistillationJobStore(Path path, Clock clock) throws Exception {
        this(path, clock, DistillationJobStore::appendFile);
    }
    DistillationJobStore(Path path, Clock clock, AppendOperation appendOperation) throws Exception {
        this.path = Objects.requireNonNull(path, "path");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.appendOperation = Objects.requireNonNull(appendOperation, "appendOperation");
        if (Files.isRegularFile(path)) for (String line : Files.readAllLines(path)) if (!line.isBlank()) {
            try {
                DistillationJob job = MAPPER.readValue(line, DistillationJob.class);
                jobs.put(job.id(), job); byKey.put(job.idempotencyKey(), job.id());
            } catch (Exception corrupt) {
                quarantine(line, corrupt);
            }
        }
    }
    public synchronized DistillationJob create(String sessionId, String key, int maxRetries) throws Exception {
        String existing = byKey.get(key);
        if (existing != null) return jobs.get(existing);
        DistillationJob job = DistillationJob.pending(UUID.randomUUID().toString(), sessionId, key, maxRetries, now());
        append(job); jobs.put(job.id(), job); byKey.put(key, job.id()); return job;
    }
    public synchronized Optional<DistillationJob> claim(Duration lease) throws Exception {
        if (lease == null || lease.isZero() || lease.isNegative()) throw new IllegalArgumentException("lease must be positive");
        long now = now();
        recoverExpired(now);
        for (DistillationJob job : jobs.values()) {
            if (job.status() == DistillationJobStatus.PENDING
                    || job.status() == DistillationJobStatus.RETRY_WAIT && job.leaseUntilMillis() <= now) {
                DistillationJob claimed = new DistillationJob(job.id(), job.sessionId(), job.idempotencyKey(), DistillationJobStatus.RUNNING,
                        job.attempts()+1, job.maxRetries(), now + lease.toMillis(), "", now);
                append(claimed); jobs.put(job.id(), claimed); return Optional.of(claimed);
            }
        }
        return Optional.empty();
    }
    public synchronized DistillationJob renewLease(String id, Duration lease) throws Exception {
        if (lease == null || lease.isZero() || lease.isNegative()) throw new IllegalArgumentException("lease must be positive");
        DistillationJob job = require(id);
        if (job.status() != DistillationJobStatus.RUNNING) throw new IllegalStateException("job is not running: " + job.status());
        DistillationJob renewed = new DistillationJob(job.id(), job.sessionId(), job.idempotencyKey(), job.status(), job.attempts(),
                job.maxRetries(), now() + lease.toMillis(), job.error(), now());
        append(renewed); jobs.put(id, renewed); return renewed;
    }
    public synchronized DistillationJob retryNow(String id) throws Exception {
        DistillationJob job = require(id);
        if (job.status() != DistillationJobStatus.DEAD_LETTER && job.status() != DistillationJobStatus.SKIPPED)
            throw new IllegalStateException("only dead-letter or skipped jobs can be retried");
        DistillationJob retried = new DistillationJob(job.id(), job.sessionId(), job.idempotencyKey(), DistillationJobStatus.RETRY_WAIT,
                job.attempts(), job.maxRetries(), 0, "manual retry", now());
        append(retried); jobs.put(id, retried); return retried;
    }
    public synchronized void complete(String id) throws Exception { transition(id, DistillationJobStatus.SUCCEEDED, ""); }
    public synchronized void skip(String id, String reason) throws Exception {
        DistillationJob job = require(id);
        if (job.status() != DistillationJobStatus.PENDING && job.status() != DistillationJobStatus.RETRY_WAIT
                && job.status() != DistillationJobStatus.RUNNING) throw new IllegalStateException("job cannot be skipped from " + job.status());
        DistillationJob next = new DistillationJob(job.id(), job.sessionId(), job.idempotencyKey(), DistillationJobStatus.SKIPPED,
                job.attempts(), job.maxRetries(), 0, reason, now());
        append(next); jobs.put(id, next);
    }
    public synchronized void fail(String id, String reason) throws Exception { fail(id, reason, Duration.ZERO); }
    public synchronized void failPermanent(String id, String reason) throws Exception {
        transition(id, DistillationJobStatus.DEAD_LETTER, reason);
    }
    public synchronized void fail(String id, String reason, Duration baseBackoff) throws Exception {
        DistillationJob job = require(id);
        var next = job.attempts() <= job.maxRetries() ? DistillationJobStatus.RETRY_WAIT : DistillationJobStatus.DEAD_LETTER;
        if (next == DistillationJobStatus.DEAD_LETTER) { transition(id, next, reason); return; }
        if (baseBackoff == null || baseBackoff.isNegative()) throw new IllegalArgumentException("retry backoff must be non-negative");
        long multiplier = 1L << Math.min(20, Math.max(0, job.attempts() - 1));
        long delay;
        try { delay = Math.multiplyExact(baseBackoff.toMillis(), multiplier); }
        catch (ArithmeticException overflow) { delay = Long.MAX_VALUE; }
        long now = now();
        long availableAt = delay >= Long.MAX_VALUE - now ? Long.MAX_VALUE : now + delay;
        DistillationJob waiting = new DistillationJob(job.id(),job.sessionId(),job.idempotencyKey(),next,
                job.attempts(),job.maxRetries(),availableAt,reason,now());
        append(waiting); jobs.put(id,waiting);
    }
    public synchronized List<DistillationJob> statuses() { return List.copyOf(jobs.values()); }
    public synchronized Optional<DistillationJob> findByIdempotencyKey(String key) { return Optional.ofNullable(byKey.get(key)).map(jobs::get); }
    private void transition(String id, DistillationJobStatus status, String error) throws Exception {
        DistillationJob job=require(id); if (job.status()!=DistillationJobStatus.RUNNING) throw new IllegalStateException("job is not running: "+job.status());
        DistillationJob next=new DistillationJob(job.id(),job.sessionId(),job.idempotencyKey(),status,job.attempts(),job.maxRetries(),0,error,now()); append(next); jobs.put(id,next);
    }
    private DistillationJob require(String id) { var j=jobs.get(id); if(j==null) throw new IllegalArgumentException("unknown job: "+id); return j; }
    private void recoverExpired(long now) throws Exception { for (DistillationJob j : List.copyOf(jobs.values())) if (j.leaseExpired(now)) { var next=new DistillationJob(j.id(),j.sessionId(),j.idempotencyKey(),DistillationJobStatus.RETRY_WAIT,j.attempts(),j.maxRetries(),0,"lease expired",now); append(next); jobs.put(j.id(),next); } }
    private void append(DistillationJob job) throws Exception {
        if(path.getParent()!=null) Files.createDirectories(path.getParent());
        appendOperation.append(path,MAPPER.writeValueAsString(job)+System.lineSeparator());
    }
    private void quarantine(String line, Exception failure) throws Exception {
        Path corrupt = path.resolveSibling(path.getFileName() + ".corrupt.jsonl");
        if (corrupt.getParent() != null) Files.createDirectories(corrupt.getParent());
        String record = MAPPER.writeValueAsString(Map.of(
                "time", now(),
                "error", failure.getClass().getSimpleName(),
                "record", line));
        Files.writeString(corrupt, record + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    private long now() { return clock.millis(); }
    private static void appendFile(Path path,String content) throws Exception {
        Files.writeString(path,content,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }
    @FunctionalInterface interface AppendOperation { void append(Path path,String content) throws Exception; }
}
