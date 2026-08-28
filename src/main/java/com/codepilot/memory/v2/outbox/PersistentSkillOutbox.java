package com.codepilot.memory.v2.outbox;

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

/** Durable at-least-once procedure handoff. Delivery is complete only after acknowledgement. */
public final class PersistentSkillOutbox {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path path;
    private final Path sourceRetractionPath;
    private final SecureStateDirectory directory;
    private final Path lockPath;
    private final Duration lockTimeout = Duration.ofSeconds(5);
    private final Clock clock;
    private final Map<String, SkillOutboxEntry> entries = new LinkedHashMap<>();
    private final Map<String, String> byKey = new LinkedHashMap<>();
    private final Map<String, SourceRetractionEntry> sourceRetractions = new LinkedHashMap<>();

    public PersistentSkillOutbox(Path path) throws Exception {
        this(path, Clock.systemUTC());
    }

    public PersistentSkillOutbox(Path path, Clock clock) throws Exception {
        Path requested = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (requested.getParent() == null || requested.getFileName() == null) {
            throw new IOException("outbox requires a named file under a state directory");
        }
        this.directory = new SecureStateDirectory(requested.getParent());
        this.path = directory.resolveFile(requested.getFileName().toString());
        this.sourceRetractionPath = directory.resolveFile(
                requested.getFileName() + ".source-retractions.jsonl");
        this.lockPath = directory.resolveFile(requested.getFileName() + ".lock");
        this.clock = Objects.requireNonNull(clock, "clock");
        withLock(() -> { reload(); return null; });
        directory.secureFile(lockPath);
    }

    public synchronized SkillOutboxEntry enqueue(ProcedureCandidate candidate, int maxRetries) throws Exception {
        return enqueueGuarded(candidate, maxRetries, OutboxEnqueueGuard.always());
    }

    /** Checks a Session tombstone while the Outbox transaction lock is held. */
    public synchronized SkillOutboxEntry enqueueGuarded(
            ProcedureCandidate candidate, int maxRetries, OutboxEnqueueGuard guard) throws Exception {
        return withLock(() -> {
        reload();
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(guard, "guard");
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be non-negative");
        String key = candidate.idempotencyKey();
        String existing = byKey.get(key);
        if (existing != null) return entries.get(existing);
        if (!guard.canEnqueue()) throw new com.codepilot.memory.v2.job.SessionDeletedException();
        SkillOutboxEntry entry = new SkillOutboxEntry(
                UUID.randomUUID().toString(), key, candidate, OutboxStatus.PENDING,
                0, maxRetries, "", 0, "", "", clock.millis());
        save(entry);
        byKey.put(key, entry.id());
        return entry;
        });
    }

    /** Returns empty without changing state when Skill delivery is disabled, avoiding a retry loop. */
    public synchronized Optional<SkillOutboxEntry> claim(Duration lease, boolean deliveryEnabled) throws Exception {
        return withLock(() -> {
        reload();
        positive(lease);
        if (!deliveryEnabled) return Optional.empty();
        long now = clock.millis();
        recoverExpired(now);
        for (SkillOutboxEntry entry : List.copyOf(entries.values())) {
            boolean ready = entry.status() == OutboxStatus.PENDING
                    || entry.status() == OutboxStatus.RETRY_WAIT && entry.leaseUntilMillis() <= now;
            if (!ready) continue;
            SkillOutboxEntry claimed = copy(entry, OutboxStatus.IN_FLIGHT, entry.attempts() + 1,
                    UUID.randomUUID().toString(), saturatingAdd(now, lease.toMillis()), "", "", now);
            save(claimed);
            return Optional.of(claimed);
        }
        return Optional.empty();
        });
    }

    public synchronized SkillOutboxEntry renewLease(String id, String leaseToken, Duration lease) throws Exception {
        return withLock(() -> {
        reload();
        positive(lease);
        SkillOutboxEntry entry = requireInFlight(id, leaseToken);
        SkillOutboxEntry renewed = copy(entry, entry.status(), entry.attempts(),
                entry.leaseToken(), saturatingAdd(clock.millis(), lease.toMillis()),
                entry.consumerReceipt(), entry.errorCode(), clock.millis());
        save(renewed);
        return renewed;
        });
    }

    /** Idempotent acknowledgement allows a consumer to repeat confirmation after a lost response. */
    public synchronized SkillOutboxEntry acknowledge(String id, String leaseToken, String consumerReceipt) throws Exception {
        return withLock(() -> {
        reload();
        SkillOutboxEntry entry = require(id);
        String receipt = required(consumerReceipt, "consumerReceipt");
        if (entry.status() == OutboxStatus.DELIVERED) {
            if (!entry.consumerReceipt().equals(receipt)) throw new IllegalStateException("entry was acknowledged with another receipt");
            return entry;
        }
        if (entry.status() != OutboxStatus.IN_FLIGHT) {
            throw new IllegalStateException("entry is not in flight: " + entry.status());
        }
        verifyLease(entry, leaseToken);
        SkillOutboxEntry delivered = copy(entry, OutboxStatus.DELIVERED, entry.attempts(),
                "", 0, receipt, "", clock.millis());
        save(delivered);
        return delivered;
        });
    }

    public synchronized SkillOutboxEntry failRetryable(String id, String leaseToken, String errorCode, Duration baseBackoff)
            throws Exception {
        return withLock(() -> {
        reload();
        SkillOutboxEntry entry = requireInFlight(id, leaseToken);
        if (baseBackoff == null || baseBackoff.isNegative()) throw new IllegalArgumentException("baseBackoff must be non-negative");
        if (entry.attempts() > entry.maxRetries()) {
            return terminal(entry, OutboxStatus.DEAD_LETTER, errorCode);
        }
        long delay = exponentialDelay(baseBackoff.toMillis(), entry.attempts());
        long now = clock.millis();
        SkillOutboxEntry waiting = copy(entry, OutboxStatus.RETRY_WAIT, entry.attempts(),
                "", saturatingAdd(now, delay), "", required(errorCode, "errorCode"), now);
        save(waiting);
        return waiting;
        });
    }

    public synchronized SkillOutboxEntry failPermanent(String id, String leaseToken, String errorCode) throws Exception {
        return withLock(() -> {
            reload();
            return terminal(requireInFlight(id, leaseToken), OutboxStatus.DEAD_LETTER, errorCode);
        });
    }

    public synchronized SkillOutboxEntry skip(String id, String reasonCode) throws Exception {
        return withLock(() -> {
        reload();
        SkillOutboxEntry entry = require(id);
        if (!isPending(entry.status())) throw new IllegalStateException("entry cannot be skipped from " + entry.status());
        return terminal(entry, OutboxStatus.SKIPPED, reasonCode);
        });
    }

    public synchronized SessionRetraction retractSession(String sessionId) throws Exception {
        return withLock(() -> {
        reload();
        String session = required(sessionId, "sessionId");
        List<SkillOutboxEntry> retracted = new ArrayList<>();
        List<SkillOutboxEntry> delivered = new ArrayList<>();
        for (SkillOutboxEntry entry : List.copyOf(entries.values())) {
            if (!entry.candidate().sessionId().equals(session)) continue;
            if (entry.status() == OutboxStatus.DELIVERED) {
                delivered.add(entry);
                enqueueSourceRetraction(entry);
            } else if (isPending(entry.status())) {
                retracted.add(terminal(entry, OutboxStatus.RETRACTED, "session-deleted"));
            }
        }
        return new SessionRetraction(retracted, delivered);
        });
    }

    public synchronized Optional<SkillOutboxEntry> findByIdempotencyKey(String key) {
        return Optional.ofNullable(byKey.get(key)).map(entries::get);
    }

    public synchronized List<SkillOutboxEntry> statuses() {
        return List.copyOf(entries.values());
    }

    public synchronized List<PendingSourceRetraction> pendingSourceRetractions() throws Exception {
        return withLock(() -> {
            reload();
            var pending = new ArrayList<PendingSourceRetraction>();
            for (SourceRetractionEntry retraction : sourceRetractions.values()) {
                if (retraction.status() != SourceRetractionStatus.PENDING) continue;
                SkillOutboxEntry delivered = require(retraction.outboxEntryId());
                pending.add(new PendingSourceRetraction(retraction, delivered));
            }
            return List.copyOf(pending);
        });
    }

    public synchronized SourceRetractionEntry acknowledgeSourceRetraction(
            String idempotencyKey, String governanceReceipt) throws Exception {
        return withLock(() -> {
            reload();
            String key = required(idempotencyKey, "idempotencyKey");
            String receipt = required(governanceReceipt, "governanceReceipt");
            SourceRetractionEntry current = sourceRetractions.get(key);
            if (current == null) throw new IllegalArgumentException("unknown source retraction");
            if (current.status() == SourceRetractionStatus.PROPAGATED) {
                if (!current.governanceReceipt().equals(receipt)) {
                    throw new IllegalStateException("source retraction has another receipt");
                }
                return current;
            }
            SourceRetractionEntry propagated = new SourceRetractionEntry(key,
                    current.outboxEntryId(), SourceRetractionStatus.PROPAGATED,
                    receipt, clock.millis());
            saveSourceRetraction(propagated);
            return propagated;
        });
    }

    public synchronized List<SourceRetractionEntry> sourceRetractionStatuses() throws Exception {
        return withLock(() -> { reload(); return List.copyOf(sourceRetractions.values()); });
    }

    private void reload() throws Exception {
        entries.clear();
        byKey.clear();
        if (Files.isRegularFile(path)) {
            int lineNumber = 0;
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                lineNumber++;
                if (line.isBlank()) continue;
                try {
                    SkillOutboxEntry entry = MAPPER.readValue(line, SkillOutboxEntry.class);
                    validateTransition(entries.get(entry.id()), entry);
                    String duplicateId = byKey.get(entry.idempotencyKey());
                    if (duplicateId != null && !duplicateId.equals(entry.id())) {
                        throw new IllegalStateException("idempotency key belongs to another outbox entry");
                    }
                    entries.put(entry.id(), entry);
                    byKey.put(entry.idempotencyKey(), entry.id());
                } catch (Exception failure) {
                    quarantine(lineNumber, failure);
                }
            }
        }
        reloadSourceRetractions();
    }

    private <T> T withLock(LockedOperation<T> operation) throws Exception {
        return BoundedFileLock.execute(lockPath, lockTimeout, operation::run);
    }

    private void recoverExpired(long now) throws Exception {
        for (SkillOutboxEntry entry : List.copyOf(entries.values())) {
            if (entry.leaseExpired(now)) {
                SkillOutboxEntry waiting = copy(entry, OutboxStatus.RETRY_WAIT, entry.attempts(),
                        "", 0, "", "lease-expired", now);
                save(waiting);
            }
        }
    }

    private SkillOutboxEntry terminal(SkillOutboxEntry entry, OutboxStatus status, String errorCode)
            throws Exception {
        SkillOutboxEntry terminal = copy(entry, status, entry.attempts(), "", 0, entry.consumerReceipt(),
                required(errorCode, "errorCode"), clock.millis());
        save(terminal);
        return terminal;
    }

    private void save(SkillOutboxEntry entry) throws Exception {
        validateTransition(entries.get(entry.id()), entry);
        String duplicateId = byKey.get(entry.idempotencyKey());
        if (duplicateId != null && !duplicateId.equals(entry.id())) {
            throw new IllegalStateException("idempotency key belongs to another outbox entry");
        }
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        appendFile(path, MAPPER.writeValueAsString(entry) + System.lineSeparator());
        directory.secureFile(path);
        entries.put(entry.id(), entry);
    }

    private void enqueueSourceRetraction(SkillOutboxEntry delivered) throws Exception {
        SourceRetractionEntry existing = sourceRetractions.get(delivered.idempotencyKey());
        if (existing != null) return;
        saveSourceRetraction(new SourceRetractionEntry(delivered.idempotencyKey(), delivered.id(),
                SourceRetractionStatus.PENDING, "", clock.millis()));
    }

    private void reloadSourceRetractions() throws Exception {
        sourceRetractions.clear();
        if (!Files.isRegularFile(sourceRetractionPath)) return;
        for (String line : Files.readAllLines(sourceRetractionPath, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            SourceRetractionEntry next = MAPPER.readValue(line, SourceRetractionEntry.class);
            SourceRetractionEntry previous = sourceRetractions.get(next.idempotencyKey());
            validateSourceRetractionTransition(previous, next);
            sourceRetractions.put(next.idempotencyKey(), next);
        }
    }

    private void saveSourceRetraction(SourceRetractionEntry entry) throws Exception {
        validateSourceRetractionTransition(sourceRetractions.get(entry.idempotencyKey()), entry);
        appendFile(sourceRetractionPath,
                MAPPER.writeValueAsString(entry) + System.lineSeparator());
        directory.secureFile(sourceRetractionPath);
        sourceRetractions.put(entry.idempotencyKey(), entry);
    }

    private static void validateSourceRetractionTransition(
            SourceRetractionEntry previous, SourceRetractionEntry next) {
        if (previous == null) {
            if (next.status() != SourceRetractionStatus.PENDING) {
                throw new IllegalStateException("source retraction journal must start pending");
            }
            return;
        }
        if (!previous.outboxEntryId().equals(next.outboxEntryId())) {
            throw new IllegalStateException("source retraction identity changed");
        }
        if (next.updatedAtMillis() < previous.updatedAtMillis()) {
            throw new IllegalStateException("source retraction time moved backwards");
        }
        if (previous.status() == SourceRetractionStatus.PROPAGATED && !previous.equals(next)) {
            throw new IllegalStateException("propagated source retraction is immutable");
        }
        if (previous.status() == SourceRetractionStatus.PENDING
                && next.status() == SourceRetractionStatus.PENDING && !previous.equals(next)) {
            throw new IllegalStateException("pending source retraction identity changed");
        }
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

    private SkillOutboxEntry require(String id) {
        SkillOutboxEntry entry = entries.get(id);
        if (entry == null) throw new IllegalArgumentException("unknown outbox entry: " + id);
        return entry;
    }

    private SkillOutboxEntry requireInFlight(String id, String leaseToken) {
        SkillOutboxEntry entry = require(id);
        if (entry.status() != OutboxStatus.IN_FLIGHT) {
            throw new IllegalStateException("entry is not in flight: " + entry.status());
        }
        verifyLease(entry, leaseToken);
        return entry;
    }

    private static boolean isPending(OutboxStatus status) {
        return status == OutboxStatus.PENDING
                || status == OutboxStatus.RETRY_WAIT
                || status == OutboxStatus.IN_FLIGHT;
    }

    private static void validateTransition(SkillOutboxEntry previous, SkillOutboxEntry next) {
        if (previous == null) {
            if (next.status() != OutboxStatus.PENDING || next.attempts() != 0) {
                throw new IllegalStateException("outbox journal must start with a pending state");
            }
            return;
        }
        if (!previous.idempotencyKey().equals(next.idempotencyKey())
                || !previous.candidate().equals(next.candidate())
                || previous.maxRetries() != next.maxRetries()) {
            throw new IllegalStateException("immutable outbox identity changed");
        }
        if (next.updatedAtMillis() < previous.updatedAtMillis()) {
            throw new IllegalStateException("outbox update time moved backwards");
        }
        boolean allowed = switch (previous.status()) {
            case PENDING, RETRY_WAIT -> next.status() == OutboxStatus.IN_FLIGHT
                    || next.status() == OutboxStatus.SKIPPED
                    || next.status() == OutboxStatus.RETRACTED;
            case IN_FLIGHT -> next.status() == OutboxStatus.IN_FLIGHT
                    || next.status() == OutboxStatus.RETRY_WAIT
                    || next.status() == OutboxStatus.DELIVERED
                    || next.status() == OutboxStatus.SKIPPED
                    || next.status() == OutboxStatus.RETRACTED
                    || next.status() == OutboxStatus.DEAD_LETTER;
            case DELIVERED, SKIPPED, RETRACTED, DEAD_LETTER -> previous.equals(next);
        };
        if (!allowed) throw new IllegalStateException("invalid outbox state transition");
        int expectedAttempts = next.status() == OutboxStatus.IN_FLIGHT
                && previous.status() != OutboxStatus.IN_FLIGHT
                ? previous.attempts() + 1 : previous.attempts();
        if (next.attempts() != expectedAttempts) throw new IllegalStateException("invalid outbox attempt count");
        if (previous.status() == OutboxStatus.IN_FLIGHT && next.status() == OutboxStatus.IN_FLIGHT
                && !previous.leaseToken().equals(next.leaseToken())) {
            throw new IllegalStateException("in-flight lease token changed without a new claim");
        }
    }

    private static SkillOutboxEntry copy(
            SkillOutboxEntry entry, OutboxStatus status, int attempts, String leaseToken, long leaseUntil,
            String receipt, String errorCode, long updatedAt) {
        return new SkillOutboxEntry(entry.id(), entry.idempotencyKey(), entry.candidate(), status,
                attempts, entry.maxRetries(), leaseToken, leaseUntil, receipt, errorCode, updatedAt);
    }

    private static void verifyLease(SkillOutboxEntry entry, String leaseToken) {
        if (!entry.leaseToken().equals(required(leaseToken, "leaseToken"))) {
            throw new IllegalStateException("outbox lease is no longer owned by this consumer");
        }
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

    private static void positive(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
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
    private interface LockedOperation<T> {
        T run() throws Exception;
    }
}
