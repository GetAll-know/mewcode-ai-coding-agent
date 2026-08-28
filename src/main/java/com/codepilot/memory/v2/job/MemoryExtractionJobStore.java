package com.codepilot.memory.v2.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.store.BoundedFileLock;
import com.codepilot.memory.v2.store.SecureStateDirectory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Append-only JSONL task store with idempotent enqueue, leases, retry and dead letters. */
public final class MemoryExtractionJobStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path path;
    private final Path deletionBarrierPath;
    private final SecureStateDirectory directory;
    private final Path lockPath;
    private final Duration lockTimeout = Duration.ofSeconds(5);
    private final Clock clock;
    private final AppendOperation appendOperation;
    private final Map<String, ExtractionJob> jobs = new LinkedHashMap<>();
    private final Map<String, String> byKey = new LinkedHashMap<>();
    private final Map<String, DeletionBarrier> deletedSessions = new LinkedHashMap<>();

    public MemoryExtractionJobStore(Path path) throws Exception {
        this(path, Clock.systemUTC(), MemoryExtractionJobStore::appendFile);
    }

    public MemoryExtractionJobStore(Path path, Clock clock) throws Exception {
        this(path, clock, MemoryExtractionJobStore::appendFile);
    }

    MemoryExtractionJobStore(Path path, Clock clock, AppendOperation appendOperation) throws Exception {
        Path requested = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (requested.getParent() == null || requested.getFileName() == null) {
            throw new IOException("job store requires a named file under a state directory");
        }
        this.directory = new SecureStateDirectory(requested.getParent());
        this.path = directory.resolveFile(requested.getFileName().toString());
        this.deletionBarrierPath = directory.resolveFile(requested.getFileName() + ".deleted-sessions.jsonl");
        this.lockPath = directory.resolveFile(requested.getFileName() + ".lock");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.appendOperation = Objects.requireNonNull(appendOperation, "appendOperation");
        withLock(() -> { reload(); return null; });
        directory.secureFile(lockPath);
    }

    public synchronized ExtractionJob create(
            String sessionId,
            ExtractionJobMetadata metadata,
            int maxRetries) throws Exception {
        return withLock(() -> {
        reload();
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be non-negative");
        String key = ExtractionJob.idempotencyKey(sessionId, metadata.policyVersion());
        String existing = byKey.get(key);
        if (existing != null) return jobs.get(existing);
        long now = clock.millis();
        ExtractionJob job = new ExtractionJob(
                UUID.randomUUID().toString(), sessionId, key, metadata, ExtractionJobStatus.PENDING,
                0, maxRetries, "", 0, "not-run", "", 0, now);
        save(job);
        if (deletedSessions.containsKey(sessionId)) {
            job = transitionWithoutLease(job, ExtractionJobStatus.CANCELLED, "session-deleted", 0);
        }
        byKey.put(key, job.id());
        return job;
        });
    }

    public synchronized Optional<ExtractionJob> claim(Duration lease, SessionTombstoneChecker tombstones)
            throws Exception {
        return withLock(() -> {
        reload();
        requirePositive(lease, "lease");
        Objects.requireNonNull(tombstones, "tombstones");
        long now = clock.millis();
        recoverExpired(now);
        for (ExtractionJob job : List.copyOf(jobs.values())) {
            boolean ready = job.status() == ExtractionJobStatus.PENDING
                    || job.status() == ExtractionJobStatus.RETRY_WAIT && job.leaseUntilMillis() <= now;
            if (!ready) continue;
            if (deletedSessions.containsKey(job.sessionId()) || tombstones.isDeleted(job.sessionId())) {
                transitionWithoutLease(job, ExtractionJobStatus.SKIPPED, "session-deleted", 0);
                continue;
            }
            ExtractionJob claimed = copy(job, ExtractionJobStatus.RUNNING, job.attempts() + 1,
                    UUID.randomUUID().toString(), saturatingAdd(now, lease.toMillis()),
                    job.validationResult(), "", job.commitSequence(), now);
            save(claimed);
            return Optional.of(claimed);
        }
        return Optional.empty();
        });
    }

    public synchronized ExtractionJob renewLease(String id, String leaseToken, Duration lease) throws Exception {
        return withLock(() -> {
        reload();
        requirePositive(lease, "lease");
        ExtractionJob job = requireRunning(id, leaseToken);
        ExtractionJob renewed = copy(job, job.status(), job.attempts(), job.leaseToken(),
                saturatingAdd(clock.millis(), lease.toMillis()),
                job.validationResult(), job.errorCode(), job.commitSequence(), clock.millis());
        save(renewed);
        return renewed;
        });
    }

    public synchronized ExtractionJob recordValidation(String id, String leaseToken, String resultCode) throws Exception {
        return withLock(() -> {
        reload();
        ExtractionJob job = requireRunning(id, leaseToken);
        if (resultCode == null || resultCode.isBlank()) throw new IllegalArgumentException("resultCode is required");
        ExtractionJob updated = copy(job, job.status(), job.attempts(), job.leaseToken(), job.leaseUntilMillis(),
                resultCode, job.errorCode(), job.commitSequence(), clock.millis());
        save(updated);
        return updated;
        });
    }

    public synchronized ExtractionJob complete(String id, String leaseToken, long commitSequence) throws Exception {
        return withLock(() -> {
        reload();
        if (commitSequence <= 0) throw new IllegalArgumentException("commitSequence must be positive");
        ExtractionJob job = requireRunning(id, leaseToken);
        ExtractionJob completed = copy(job, ExtractionJobStatus.SUCCEEDED, job.attempts(), "", 0,
                job.validationResult(), "", commitSequence, clock.millis());
        save(completed);
        return completed;
        });
    }

    public synchronized ExtractionJob skip(String id, String leaseToken, String reasonCode) throws Exception {
        return withLock(() -> {
        reload();
        ExtractionJob job = requireRunning(id, leaseToken);
        return transitionWithoutLease(job, ExtractionJobStatus.SKIPPED, required(reasonCode, "reasonCode"), 0);
        });
    }

    public synchronized ExtractionJob failPermanent(String id, String leaseToken, String errorCode) throws Exception {
        return withLock(() -> {
        reload();
        ExtractionJob job = requireRunning(id, leaseToken);
        return transitionWithoutLease(job, ExtractionJobStatus.DEAD_LETTER, required(errorCode, "errorCode"), 0);
        });
    }

    public synchronized ExtractionJob failRetryable(String id, String leaseToken, String errorCode, Duration baseBackoff)
            throws Exception {
        return withLock(() -> {
        reload();
        ExtractionJob job = requireRunning(id, leaseToken);
        if (baseBackoff == null || baseBackoff.isNegative()) {
            throw new IllegalArgumentException("baseBackoff must be non-negative");
        }
        if (job.attempts() > job.maxRetries()) {
            return transitionWithoutLease(job, ExtractionJobStatus.DEAD_LETTER,
                    required(errorCode, "errorCode"), 0);
        }
        long delay = exponentialDelay(baseBackoff.toMillis(), job.attempts());
        long now = clock.millis();
        long availableAt = saturatingAdd(now, delay);
        ExtractionJob waiting = copy(job, ExtractionJobStatus.RETRY_WAIT, job.attempts(), "", availableAt,
                job.validationResult(), required(errorCode, "errorCode"), job.commitSequence(), now);
        save(waiting);
        return waiting;
        });
    }

    public synchronized int cancelSession(String sessionId, String reasonCode) throws Exception {
        return withLock(() -> {
        reload();
        String requiredSession = required(sessionId, "sessionId");
        String reason = required(reasonCode, "reasonCode");
        persistDeletionBarrier(requiredSession, reason);
        int cancelled = 0;
        for (ExtractionJob job : List.copyOf(jobs.values())) {
            if (job.sessionId().equals(requiredSession) && isActive(job.status())) {
                transitionWithoutLease(job, ExtractionJobStatus.CANCELLED, reason, 0);
                cancelled++;
            }
        }
        return cancelled;
        });
    }

    public synchronized Optional<ExtractionJob> findByIdempotencyKey(String key) {
        return Optional.ofNullable(byKey.get(key)).map(jobs::get);
    }

    public synchronized List<ExtractionJob> statuses() {
        return List.copyOf(jobs.values());
    }

    public synchronized ExtractionJob requireRunning(String id, String leaseToken) {
        ExtractionJob job = require(id);
        if (job.status() != ExtractionJobStatus.RUNNING) {
            throw new IllegalStateException("job is not running: " + job.status());
        }
        if (!job.leaseToken().equals(required(leaseToken, "leaseToken"))) {
            throw new IllegalStateException("job lease is no longer owned by this worker");
        }
        return job;
    }

    private void reload() throws Exception {
        jobs.clear();
        byKey.clear();
        reloadDeletionBarriers();
        if (!Files.isRegularFile(path)) return;
        int lineNumber = 0;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            lineNumber++;
            if (line.isBlank()) continue;
            try {
                ExtractionJob job = MAPPER.readValue(line, ExtractionJob.class);
                validateTransition(jobs.get(job.id()), job);
                String duplicateId = byKey.get(job.idempotencyKey());
                if (duplicateId != null && !duplicateId.equals(job.id())) {
                    throw new IllegalStateException("idempotency key belongs to another job");
                }
                jobs.put(job.id(), job);
                byKey.put(job.idempotencyKey(), job.id());
            } catch (Exception failure) {
                quarantine(lineNumber, failure);
            }
        }
    }

    private void reloadDeletionBarriers() throws Exception {
        deletedSessions.clear();
        if (!Files.isRegularFile(deletionBarrierPath)) return;
        int lineNumber = 0;
        for (String line : Files.readAllLines(deletionBarrierPath, StandardCharsets.UTF_8)) {
            lineNumber++; if (line.isBlank()) continue;
            try {
                DeletionBarrier barrier = MAPPER.readValue(line, DeletionBarrier.class);
                DeletionBarrier existing = deletedSessions.putIfAbsent(barrier.sessionId(), barrier);
                if (existing != null && !existing.equals(barrier)) {
                    throw new IllegalStateException("conflicting Session deletion barrier");
                }
            } catch (Exception failure) {
                throw new IllegalStateException("invalid Session deletion barrier line " + lineNumber, failure);
            }
        }
    }

    private void persistDeletionBarrier(String sessionId, String reasonCode) throws Exception {
        if (deletedSessions.containsKey(sessionId)) return;
        DeletionBarrier barrier = new DeletionBarrier(sessionId, reasonCode, clock.millis());
        appendFile(deletionBarrierPath, MAPPER.writeValueAsString(barrier) + System.lineSeparator());
        directory.secureFile(deletionBarrierPath);
        deletedSessions.put(sessionId, barrier);
    }

    private <T> T withLock(LockedOperation<T> operation) throws Exception {
        return BoundedFileLock.execute(lockPath, lockTimeout, operation::run);
    }

    private void recoverExpired(long now) throws Exception {
        for (ExtractionJob job : List.copyOf(jobs.values())) {
            if (job.leaseExpired(now)) {
                transitionWithoutLease(job, ExtractionJobStatus.RETRY_WAIT, "lease-expired", 0);
            }
        }
    }

    private ExtractionJob transitionWithoutLease(
            ExtractionJob job, ExtractionJobStatus status, String errorCode, long commitSequence) throws Exception {
        ExtractionJob next = copy(job, status, job.attempts(), "", 0, job.validationResult(),
                errorCode, commitSequence, clock.millis());
        save(next);
        return next;
    }

    private void save(ExtractionJob job) throws Exception {
        validateTransition(jobs.get(job.id()), job);
        String duplicateId = byKey.get(job.idempotencyKey());
        if (duplicateId != null && !duplicateId.equals(job.id())) {
            throw new IllegalStateException("idempotency key belongs to another job");
        }
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        appendOperation.append(path, MAPPER.writeValueAsString(job) + System.lineSeparator());
        directory.secureFile(path);
        jobs.put(job.id(), job);
    }

    private void quarantine(int lineNumber, Exception failure) throws Exception {
        Path corrupt = path.resolveSibling(path.getFileName() + ".corrupt.jsonl");
        if (alreadyQuarantined(corrupt, lineNumber)) return;
        String record = MAPPER.writeValueAsString(Map.of(
                "line", lineNumber,
                "error", failure.getClass().getSimpleName(),
                "time", clock.millis()));
        appendFile(corrupt, record + System.lineSeparator());
        directory.secureFile(corrupt);
    }

    private static boolean alreadyQuarantined(Path corrupt, int lineNumber) {
        if (!Files.isRegularFile(corrupt)) return false;
        try {
            for (String line : Files.readAllLines(corrupt, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && MAPPER.readTree(line).path("line").asInt(-1) == lineNumber) return true;
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private ExtractionJob require(String id) {
        ExtractionJob job = jobs.get(id);
        if (job == null) throw new IllegalArgumentException("unknown job: " + id);
        return job;
    }

    private static boolean isActive(ExtractionJobStatus status) {
        return status == ExtractionJobStatus.PENDING
                || status == ExtractionJobStatus.RUNNING
                || status == ExtractionJobStatus.RETRY_WAIT;
    }

    private static void validateTransition(ExtractionJob previous, ExtractionJob next) {
        if (previous == null) {
            if (next.status() != ExtractionJobStatus.PENDING || next.attempts() != 0
                    || next.commitSequence() != 0) {
                throw new IllegalStateException("job journal must start with a pending state");
            }
            return;
        }
        if (!previous.sessionId().equals(next.sessionId())
                || !previous.idempotencyKey().equals(next.idempotencyKey())
                || !previous.metadata().equals(next.metadata())
                || previous.maxRetries() != next.maxRetries()) {
            throw new IllegalStateException("immutable job identity changed");
        }
        if (next.updatedAtMillis() < previous.updatedAtMillis()) {
            throw new IllegalStateException("job update time moved backwards");
        }
        boolean allowed = switch (previous.status()) {
            case PENDING -> next.status() == ExtractionJobStatus.RUNNING
                    || next.status() == ExtractionJobStatus.CANCELLED
                    || next.status() == ExtractionJobStatus.SKIPPED;
            case RETRY_WAIT -> next.status() == ExtractionJobStatus.RUNNING
                    || next.status() == ExtractionJobStatus.CANCELLED
                    || next.status() == ExtractionJobStatus.SKIPPED;
            case RUNNING -> next.status() == ExtractionJobStatus.RUNNING
                    || next.status() == ExtractionJobStatus.RETRY_WAIT
                    || next.status() == ExtractionJobStatus.SUCCEEDED
                    || next.status() == ExtractionJobStatus.SKIPPED
                    || next.status() == ExtractionJobStatus.CANCELLED
                    || next.status() == ExtractionJobStatus.DEAD_LETTER;
            case SUCCEEDED, SKIPPED, CANCELLED, DEAD_LETTER -> previous.equals(next);
        };
        if (!allowed) throw new IllegalStateException("invalid job state transition");
        int expectedAttempts = next.status() == ExtractionJobStatus.RUNNING
                && previous.status() != ExtractionJobStatus.RUNNING
                ? previous.attempts() + 1 : previous.attempts();
        if (next.attempts() != expectedAttempts) throw new IllegalStateException("invalid job attempt count");
        if (previous.status() == ExtractionJobStatus.RUNNING && next.status() == ExtractionJobStatus.RUNNING
                && !previous.leaseToken().equals(next.leaseToken())) {
            throw new IllegalStateException("running job lease token changed without a new claim");
        }
        if (next.status() == ExtractionJobStatus.SUCCEEDED && next.commitSequence() <= 0) {
            throw new IllegalStateException("successful job requires a commit sequence");
        }
    }

    private static ExtractionJob copy(
            ExtractionJob job, ExtractionJobStatus status, int attempts, String leaseToken, long leaseUntil,
            String validationResult, String errorCode, long commitSequence, long updatedAt) {
        return new ExtractionJob(job.id(), job.sessionId(), job.idempotencyKey(), job.metadata(), status,
                attempts, job.maxRetries(), leaseToken, leaseUntil, validationResult, errorCode, commitSequence, updatedAt);
    }

    private static long exponentialDelay(long baseMillis, int attempt) {
        int shift = Math.min(20, Math.max(0, attempt - 1));
        if (baseMillis > (Long.MAX_VALUE >> shift)) return Long.MAX_VALUE;
        return baseMillis << shift;
    }

    private static long saturatingAdd(long left, long right) {
        if (right > Long.MAX_VALUE - left) return Long.MAX_VALUE;
        return left + right;
    }

    private static void requirePositive(Duration duration, String field) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static void appendFile(Path path, String content) throws IOException {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(path,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
             var ignored = channel.lock()) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    @FunctionalInterface
    interface AppendOperation {
        void append(Path path, String content) throws Exception;
    }

    @FunctionalInterface
    private interface LockedOperation<T> {
        T run() throws Exception;
    }

    private record DeletionBarrier(String sessionId, String reasonCode, long deletedAtMillis) {
        private DeletionBarrier {
            sessionId = required(sessionId, "sessionId");
            reasonCode = required(reasonCode, "reasonCode");
            if (deletedAtMillis < 0) throw new IllegalArgumentException("deletedAtMillis must be non-negative");
        }
    }
}
