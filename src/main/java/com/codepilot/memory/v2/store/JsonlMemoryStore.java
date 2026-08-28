package com.codepilot.memory.v2.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;
import com.codepilot.memory.v2.model.MemoryEventEnvelope;
import com.codepilot.memory.v2.model.MemoryEventFormatConverter;
import com.codepilot.memory.v2.model.MemoryRecordJson;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** JSON-lines truth store with deterministic replay and a rebuildable snapshot. */
public final class JsonlMemoryStore implements MemoryStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path eventsPath;
    private final Path projectionPath;
    private final Path lockPath;
    private final Path generationsPath;
    private final Path generationPointerPath;
    private final String scopeKey;
    private final Duration lockTimeout;
    private final DeletedSessionSource deletedSessions;
    private final EncryptedPayloadCodec encryptedPayloads;
    private final StorageWriteFaultInjector writeFaults;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile State state;

    public JsonlMemoryStore(Path stateRoot, String scopeKey) throws Exception {
        this(stateRoot, scopeKey, Duration.ofSeconds(5), null,
                DeletedSessionSource.empty(), StorageWriteFaultInjector.none());
    }

    public JsonlMemoryStore(Path stateRoot, String scopeKey, Duration lockTimeout,
                            boolean allowSensitive) throws Exception {
        this(stateRoot, scopeKey, lockTimeout, allowSensitive, DeletedSessionSource.empty());
    }

    public JsonlMemoryStore(Path stateRoot, String scopeKey, Duration lockTimeout,
                            boolean allowSensitive, DeletedSessionSource deletedSessions) throws Exception {
        this(stateRoot, scopeKey, lockTimeout, plaintextProvider(allowSensitive), deletedSessions,
                StorageWriteFaultInjector.none());
    }

    public JsonlMemoryStore(Path stateRoot, String scopeKey, Duration lockTimeout,
                            MemoryEncryptionProvider encryption,
                            DeletedSessionSource deletedSessions) throws Exception {
        this(stateRoot, scopeKey, lockTimeout, encryption, deletedSessions, StorageWriteFaultInjector.none());
    }

    JsonlMemoryStore(Path stateRoot, String scopeKey, Duration lockTimeout,
                     MemoryEncryptionProvider encryption, DeletedSessionSource deletedSessions,
                     StorageWriteFaultInjector writeFaults) throws Exception {
        if (scopeKey == null || scopeKey.isBlank()) throw new IllegalArgumentException("scopeKey is required");
        this.scopeKey = scopeKey;
        this.lockTimeout = Objects.requireNonNull(lockTimeout, "lockTimeout");
        if (lockTimeout.isNegative() || lockTimeout.isZero()) throw new IllegalArgumentException("lockTimeout must be positive");
        this.deletedSessions = Objects.requireNonNull(deletedSessions, "deletedSessions");
        this.encryptedPayloads = new EncryptedPayloadCodec(encryption);
        this.writeFaults = Objects.requireNonNull(writeFaults, "writeFaults");
        directory = new SecureStateDirectory(stateRoot);
        eventsPath = directory.resolveFile("events.jsonl");
        projectionPath = directory.resolveFile("projection.json");
        lockPath = directory.resolveFile("events.lock");
        generationsPath = directory.resolveDirectory("generations");
        generationPointerPath = directory.resolveFile("generation.json");
        state = BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            directory.secureFile(lockPath);
            cleanupUnreferencedTemporaryFiles();
            State loaded = load(true);
            writeProjection(loaded);
            return loaded;
        });
    }

    /** Builds sequence and hash while holding the same lock used for the append. */
    public AppendResult appendEvent(String idempotencyKey, String eventType, boolean ignorable,
                                    JsonNode payload, Instant time) throws Exception {
        return appendEventGuarded(idempotencyKey, eventType, ignorable, payload, time, () -> true);
    }

    /** Evaluates a governance guard while holding the target scope's write lock. */
    public AppendResult appendEventGuarded(String idempotencyKey, String eventType, boolean ignorable,
                                           JsonNode payload, Instant time, CheckedGuard guard) throws Exception {
        ensureOpen();
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            State latest = load(true);
            MemoryEvent duplicate = latest.byIdempotency().get(idempotencyKey);
            if (duplicate != null) {
                requireSameIdempotentCommand(duplicate, eventType, ignorable, payload);
                writeProjection(latest); state = latest; return duplicate(duplicate);
            }
            if (!Objects.requireNonNull(guard, "guard").allowed()) {
                throw new IllegalStateException("memory append rejected by governance guard");
            }
            MemoryEvent event = MemoryEventEnvelope.create(scopeKey, latest.events().size() + 1L,
                    time == null ? Instant.now() : time, idempotencyKey, eventType, ignorable,
                    Objects.requireNonNull(payload, "payload"), latest.lastHash());
            return appendLocked(latest, event);
        });
    }

    @Override public AppendResult append(MemoryEvent event) throws Exception {
        ensureOpen(); Objects.requireNonNull(event, "event");
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            State latest = load(true);
            MemoryEvent duplicate = latest.byIdempotency().get(event.idempotencyKey());
            if (duplicate != null) {
                requireSameIdempotentCommand(duplicate, event.eventType(), event.ignorable(), event.payload());
                writeProjection(latest); state = latest; return duplicate(duplicate);
            }
            return appendLocked(latest, event);
        });
    }

    @Override public MemoryPage current(MemoryFilter filter) throws Exception {
        ensureOpen(); Objects.requireNonNull(filter, "filter"); refresh();
        ArrayList<MemoryRecord> selected = new ArrayList<>();
        for (MemoryRecord record : state.projection().records()) {
            if (!filter.scopeKey().isBlank() && !filter.scopeKey().equals(record.scopeKey())) continue;
            if (!filter.types().isEmpty() && !filter.types().contains(record.type())) continue;
            if (!filter.statuses().isEmpty() && !filter.statuses().contains(record.status())) continue;
            if (!filter.ids().isEmpty() && !filter.ids().contains(record.id())) continue;
            selected.add(record);
        }
        selected.sort(Comparator.comparing(MemoryRecord::id));
        int offset = parseCursor(filter.cursor(), selected.size());
        int end = Math.min(selected.size(), offset + filter.limit());
        return new MemoryPage(selected.subList(offset, end), end < selected.size() ? Integer.toString(end) : "");
    }

    @Override public List<MemoryEvent> history(UUID memoryId) throws Exception {
        ensureOpen(); Objects.requireNonNull(memoryId, "memoryId"); refresh();
        String expected = memoryId.toString();
        return state.events().stream().filter(event -> {
            JsonNode payload = event.payload();
            if (expected.equals(payload.path("memoryId").asText())) return true;
            return expected.equals(payload.path("record").path("id").asText());
        }).toList();
    }

    @Override public List<MemoryRecord> allCurrent() throws Exception {
        ensureOpen(); refresh(); return state.projection().records();
    }

    /** Raw event projection used only to finish tombstone propagation durably. */
    public List<MemoryRecord> allCurrentBeforeTombstones() throws Exception {
        ensureOpen(); refresh(); return state.rawProjection().records();
    }

    public long lastSequence() throws Exception { ensureOpen(); refresh(); return state.events().size(); }
    public String lastHash() throws Exception { ensureOpen(); refresh(); return state.lastHash(); }
    public boolean recoveredTornTail() { return state.recoveredTornTail(); }

    /** Creates a validated immutable generation, then atomically switches the pointer. */
    public CompactionResult compact() throws Exception {
        ensureOpen();
        return BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            State latest = load(true);
            if (latest.events().isEmpty()) return new CompactionResult("", 0, "", true);
            String generation = "gen-" + latest.events().size() + "-" + UUID.randomUUID();
            Path staging = directory.resolveNested(generationsPath, ".pending-" + UUID.randomUUID());
            Path committed = directory.resolveNested(generationsPath, generation);
            Files.createDirectory(staging); directory.secureDirectory(staging);
            try {
                Path segment = directory.resolveNested(staging, "events.jsonl");
                Path snapshot = directory.resolveNested(staging, "snapshot.json");
                writeForced(segment, storedEventBytes()); directory.secureFile(segment);
                writeForced(snapshot, encryptedPayloads.encode(
                        MAPPER.writeValueAsBytes(projectionJson(latest)), projectionPurpose()));
                directory.secureFile(snapshot);
                verifyGeneration(segment, snapshot, latest.events().size(), latest.lastHash());
                Files.move(staging, committed, StandardCopyOption.ATOMIC_MOVE);

                ObjectNode pointer = MAPPER.createObjectNode(); pointer.put("formatVersion", 1);
                pointer.put("generation", generation); pointer.put("lastSequence", latest.events().size());
                pointer.put("lastHash", latest.lastHash());
                atomicReplace(generationPointerPath, MAPPER.writeValueAsBytes(pointer), "generation-pointer-");

                // The pointer is authoritative. A crash before this replacement leaves an exact
                // duplicate active segment, which load() recognizes and clears under the lock.
                atomicReplace(eventsPath, new byte[0], "events-active-");
                State compacted = load(false); writeProjection(compacted); state = compacted;
                return new CompactionResult(generation, latest.events().size(), latest.lastHash(), false);
            } finally {
                if (Files.exists(staging)) {
                    try (var children = Files.list(staging)) {
                        for (Path child : children.toList()) Files.deleteIfExists(child);
                    }
                    Files.deleteIfExists(staging);
                }
            }
        });
    }

    /** Replays the truth source and replaces the derived projection. */
    public void rebuildProjection() throws Exception {
        ensureOpen();
        state = BoundedFileLock.execute(lockPath, lockTimeout, () -> {
            State latest = load(true); writeProjection(latest); return latest;
        });
    }

    @Override public void close() { closed.set(true); }

    private AppendResult appendLocked(State latest, MemoryEvent event) throws Exception {
        validateDomainEvent(event);
        try {
            MemoryEventEnvelope.validate(event, scopeKey, latest.events().size() + 1L, latest.lastHash());
        } catch (IllegalArgumentException failure) {
            throw new MemoryStoreCorruptionException("memory event validation failed", failure);
        }
        // Domain validation must happen before the durable append; otherwise a rejected
        // transition would poison the truth source and make the next restart fail.
        MemoryProjection prospective = latest.rawProjection().copy();
        prospective.apply(event);
        directory.verifyContained(eventsPath);
        byte[] storedEvent = encryptedPayloads.encode(MAPPER.writeValueAsBytes(writeEvent(event)), eventPurpose());
        byte[] line = Arrays.copyOf(storedEvent, storedEvent.length + 1);
        line[line.length - 1] = '\n';
        ensureTrailingNewline();
        writeFaults.beforeWrite("event-append", eventsPath);
        try (FileChannel channel = FileChannel.open(eventsPath, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(line); while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        directory.secureFile(eventsPath);
        State committed = load(false);
        writeProjection(committed);
        state = committed;
        return new AppendResult(event.sequence(), event.eventId(), false);
    }

    private void refresh() throws Exception {
        state = BoundedFileLock.execute(lockPath, lockTimeout, () -> load(false));
    }

    private State load(boolean recoverTail) throws Exception {
        byte[] base = readGeneration();
        if (!Files.exists(eventsPath, LinkOption.NOFOLLOW_LINKS) && base.length == 0) {
            MemoryProjection raw = new MemoryProjection();
            MemoryProjection effective = raw.copy();
            effective.hideDeletedSessions(Set.copyOf(deletedSessions.deletedSessionIds()));
            return new State(List.of(), Map.of(), raw, effective, "", false);
        }
        byte[] active = new byte[0];
        if (Files.exists(eventsPath, LinkOption.NOFOLLOW_LINKS)) {
            directory.verifyContained(eventsPath); active = Files.readAllBytes(eventsPath);
        }
        if (base.length > 0 && active.length > 0 && isSuffix(base, active)) {
            if (!recoverTail) throw new MemoryStoreCorruptionException("generation switch left a duplicate active segment");
            truncate(0); active = new byte[0];
        }
        if (base.length > 0 && base[base.length - 1] != '\n') {
            throw new MemoryStoreCorruptionException("immutable memory generation has an incomplete tail");
        }
        byte[] bytes = new byte[base.length + active.length];
        System.arraycopy(base, 0, bytes, 0, base.length); System.arraycopy(active, 0, bytes, base.length, active.length);
        ArrayList<MemoryEvent> events = new ArrayList<>();
        LinkedHashMap<String, MemoryEvent> idempotency = new LinkedHashMap<>();
        MemoryProjection projection = new MemoryProjection();
        int start = 0; boolean recovered = false; String previousHash = "";
        for (int index = 0; index <= bytes.length; index++) {
            boolean end = index == bytes.length;
            if (!end && bytes[index] != '\n') continue;
            if (index == start) { start = index + 1; continue; }
            String line = new String(bytes, start, index - start, StandardCharsets.UTF_8);
            JsonNode raw;
            try {
                raw = MAPPER.readTree(line);
            } catch (Exception failure) {
                if (end && recoverTail && bytes.length > 0 && bytes[bytes.length - 1] != '\n') {
                    truncate(start - base.length); recovered = true; break;
                }
                throw new MemoryStoreCorruptionException("invalid memory event JSON at line " + (events.size() + 1), failure);
            }
            MemoryEvent event;
            try {
                JsonNode decoded = encryptedPayloads.decodeJson(raw, eventPurpose());
                event = MemoryEventFormatConverter.convert(decoded, scopeKey, events.size() + 1L, previousHash);
            } catch (Exception failure) {
                if (failure instanceof MemoryDecryptionException) throw failure;
                if (end && recoverTail && bytes.length > 0 && bytes[bytes.length - 1] != '\n') {
                    truncate(start - base.length); recovered = true; break;
                }
                throw new MemoryStoreCorruptionException("invalid memory event envelope at line " + (events.size() + 1), failure);
            }
            try {
                MemoryEventEnvelope.validate(event, scopeKey, events.size() + 1L, previousHash);
                validateDomainEvent(event);
                if (idempotency.putIfAbsent(event.idempotencyKey(), event) != null) {
                    throw new IllegalArgumentException("duplicate idempotency key: " + event.idempotencyKey());
                }
                projection.apply(event); events.add(event); previousHash = event.eventHash();
            } catch (Exception failure) {
                if (failure instanceof MemoryStoreCorruptionException corruption) throw corruption;
                throw new MemoryStoreCorruptionException("invalid memory event line " + (events.size() + 1), failure);
            }
            start = index + 1;
        }
        MemoryProjection effective = projection.copy();
        effective.hideDeletedSessions(Set.copyOf(deletedSessions.deletedSessionIds()));
        return new State(List.copyOf(events), Map.copyOf(idempotency), projection, effective, previousHash, recovered);
    }

    private void truncate(int size) throws IOException {
        try (FileChannel channel = FileChannel.open(eventsPath, StandardOpenOption.WRITE)) {
            channel.truncate(size); channel.force(true);
        }
    }

    private void ensureTrailingNewline() throws IOException {
        if (!Files.exists(eventsPath) || Files.size(eventsPath) == 0) return;
        try (FileChannel channel = FileChannel.open(eventsPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer last = ByteBuffer.allocate(1); channel.position(channel.size() - 1); channel.read(last); last.flip();
            if (last.get() != '\n') { channel.position(channel.size()); channel.write(ByteBuffer.wrap(new byte[]{'\n'})); channel.force(true); }
        }
    }

    private static boolean isSuffix(byte[] completeGeneration, byte[] oldActiveSegment) {
        if (oldActiveSegment.length > completeGeneration.length) return false;
        int offset = completeGeneration.length - oldActiveSegment.length;
        for (int index = 0; index < oldActiveSegment.length; index++) {
            if (completeGeneration[offset + index] != oldActiveSegment[index]) return false;
        }
        return true;
    }

    private byte[] readGeneration() throws Exception {
        if (!Files.exists(generationPointerPath, LinkOption.NOFOLLOW_LINKS)) return new byte[0];
        directory.verifyContained(generationPointerPath);
        JsonNode pointer = MAPPER.readTree(Files.readAllBytes(generationPointerPath));
        if (pointer.path("formatVersion").asInt() != 1) throw new MemoryStoreCorruptionException("unsupported generation pointer");
        String generation = pointer.path("generation").asText("");
        if (!generation.matches("gen-[1-9][0-9]*-[0-9a-fA-F-]{36}")) {
            throw new MemoryStoreCorruptionException("invalid memory generation name");
        }
        Path generationDirectory = directory.resolveNested(generationsPath, generation);
        if (!Files.isDirectory(generationDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw new MemoryStoreCorruptionException("selected memory generation is missing");
        }
        Path segment = directory.resolveNested(generationDirectory, "events.jsonl");
        Path snapshot = directory.resolveNested(generationDirectory, "snapshot.json");
        verifyGeneration(segment, snapshot, pointer.path("lastSequence").asLong(), pointer.path("lastHash").asText());
        return Files.readAllBytes(segment);
    }

    private void cleanupUnreferencedTemporaryFiles() throws IOException {
        try (var children = Files.list(directory.root())) {
            for (Path child : children.toList()) {
                String name = String.valueOf(child.getFileName());
                boolean knownTemporary = name.endsWith(".tmp") && (name.startsWith("projection-")
                        || name.startsWith("generation-pointer-") || name.startsWith("events-active-"));
                if (knownTemporary && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(child)) Files.deleteIfExists(child);
            }
        }
        try (var generations = Files.list(generationsPath)) {
            for (Path pending : generations.toList()) {
                if (!String.valueOf(pending.getFileName()).startsWith(".pending-")
                        || !Files.isDirectory(pending, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(pending)) continue;
                boolean unexpected = false;
                try (var children = Files.list(pending)) {
                    for (Path child : children.toList()) {
                        String name = String.valueOf(child.getFileName());
                        if ((!name.equals("events.jsonl") && !name.equals("snapshot.json"))
                                || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(child)) {
                            unexpected = true; break;
                        }
                    }
                }
                if (unexpected) continue;
                Files.deleteIfExists(pending.resolve("events.jsonl"));
                Files.deleteIfExists(pending.resolve("snapshot.json"));
                Files.deleteIfExists(pending);
            }
        }
    }

    private void verifyGeneration(Path segment, Path snapshot, long lastSequence, String lastHash) throws Exception {
        directory.verifyContained(segment); directory.verifyContained(snapshot);
        byte[] events = Files.readAllBytes(segment);
        if (events.length == 0 || events[events.length - 1] != '\n') {
            throw new MemoryStoreCorruptionException("memory generation segment is incomplete");
        }
        String[] lines = new String(events, StandardCharsets.UTF_8).split("\\n");
        if (lines.length != lastSequence) throw new MemoryStoreCorruptionException("memory generation sequence count mismatch");
        MemoryEvent last = null;
        String previousHash = "";
        for (int index = 0; index < lines.length; index++) {
            JsonNode stored = MAPPER.readTree(lines[index]);
            JsonNode decoded = encryptedPayloads.decodeJson(stored, eventPurpose());
            last = MemoryEventFormatConverter.convert(decoded, scopeKey, index + 1L, previousHash);
            MemoryEventEnvelope.validate(last, scopeKey, index + 1L, previousHash);
            previousHash = last.eventHash();
        }
        if (last.sequence() != lastSequence || !last.eventHash().equals(lastHash)) {
            throw new MemoryStoreCorruptionException("memory generation head mismatch");
        }
        JsonNode value = MAPPER.readTree(encryptedPayloads.decode(
                Files.readAllBytes(snapshot), projectionPurpose()));
        if (value.path("formatVersion").asInt() != 1 || value.path("lastSequence").asLong() != lastSequence
                || !value.path("lastHash").asText().equals(lastHash) || !value.path("records").isArray()) {
            throw new MemoryStoreCorruptionException("memory generation snapshot mismatch");
        }
    }

    private byte[] storedEventBytes() throws Exception {
        byte[] base = readGeneration();
        byte[] active = Files.isRegularFile(eventsPath) ? Files.readAllBytes(eventsPath) : new byte[0];
        byte[] result = Arrays.copyOf(base, base.length + active.length);
        System.arraycopy(active, 0, result, base.length, active.length);
        return result;
    }

    private static void writeForced(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
        }
    }

    private void atomicReplace(Path target, byte[] bytes, String prefix) throws Exception {
        directory.verifyContained(target);
        Path temporary = Files.createTempFile(directory.root(), prefix, ".tmp");
        try {
            directory.secureFile(temporary);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
            directory.verifyContained(temporary); directory.verifyContained(target);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            directory.secureFile(target);
        } finally { Files.deleteIfExists(temporary); }
    }

    private void writeProjection(State value) throws Exception {
        directory.verifyContained(projectionPath);
        ObjectNode root = projectionJson(value);
        Path temporary = Files.createTempFile(directory.root(), "projection-", ".tmp");
        try {
            directory.secureFile(temporary);
            byte[] bytes = encryptedPayloads.encode(MAPPER.writeValueAsBytes(root), projectionPurpose());
            writeFaults.beforeWrite("projection-replace", projectionPath);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
            directory.verifyContained(temporary); directory.verifyContained(projectionPath);
            Files.move(temporary, projectionPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            directory.secureFile(projectionPath);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static ObjectNode projectionJson(State value) {
        ObjectNode root = MAPPER.createObjectNode(); root.put("formatVersion", 1);
        root.put("lastSequence", value.events().size()); root.put("lastHash", value.lastHash());
        ArrayNode records = root.putArray("records");
        value.projection().records().forEach(item -> records.add(MemoryRecordJson.write(item)));
        return root;
    }

    private void validateSensitive(MemoryEvent event) {
        JsonNode record = event.payload().path("record");
        if (record.isMissingNode()) return;
        String sensitivity = record.path("sensitivity").asText("");
        if (Sensitivity.SECRET.name().equals(sensitivity)) throw new IllegalArgumentException("SECRET memory is forbidden");
        if (Sensitivity.SENSITIVE.name().equals(sensitivity) && !encryptedPayloads.enabled()) {
            throw new IllegalArgumentException("SENSITIVE memory requires an encryption provider");
        }
    }

    private void validateDomainEvent(MemoryEvent event) {
        try { UUID.fromString(event.eventId()); }
        catch (IllegalArgumentException failure) { throw new IllegalArgumentException("memory eventId must be a UUID", failure); }
        if (event.idempotencyKey().length() > 512 || event.eventType().length() > 128
                || event.payload().toString().getBytes(StandardCharsets.UTF_8).length > 131_072) {
            throw new IllegalArgumentException("memory event exceeds its bounded envelope contract");
        }
        if (event.eventType().toLowerCase(Locale.ROOT).contains("checkpoint")) {
            throw new IllegalArgumentException("working-memory checkpoints are forbidden in the long-term store");
        }
        if (com.codepilot.security.SensitiveText.redact(event.payload().toString()).hitCount() > 0) {
            throw new IllegalArgumentException("memory payload was rejected by sensitive-content policy");
        }
        validateSensitive(event);
        JsonNode node = event.payload().path("record");
        if (node.isMissingNode()) return;
        MemoryRecord record = MemoryRecordJson.read(node);
        if (!scopeKey.equals(record.scopeKey())) throw new IllegalArgumentException("record scope differs from store scope");
        if (record.title().length() > 512 || record.content().length() > 16_384) {
            throw new IllegalArgumentException("memory title or content exceeds the storage bound");
        }
        if (record.metadata().size() > 32 || record.metadata().entrySet().stream().anyMatch(entry ->
                entry.getKey().length() > 128 || entry.getValue().length() > 1024
                        || entry.getKey().toLowerCase(Locale.ROOT).matches(".*(trajectory|checkpoint|transcript).*"))) {
            throw new IllegalArgumentException("memory metadata exceeds its bounded, non-trajectory contract");
        }
    }

    private static AppendResult duplicate(MemoryEvent event) {
        return new AppendResult(event.sequence(), event.eventId(), true);
    }
    private static void requireSameIdempotentCommand(MemoryEvent existing, String eventType,
                                                      boolean ignorable, JsonNode payload) {
        if (!existing.eventType().equals(eventType) || existing.ignorable() != ignorable
                || !MemoryEventEnvelope.payloadEquals(existing.payload(), payload)) {
            throw new IllegalStateException("memory idempotency key was reused for another command");
        }
    }
    private static int parseCursor(String cursor, int size) {
        if (cursor == null || cursor.isBlank()) return 0;
        try { int value = Integer.parseInt(cursor); if (value < 0 || value > size) throw new IllegalArgumentException(); return value; }
        catch (RuntimeException failure) { throw new IllegalArgumentException("invalid memory cursor"); }
    }
    private void ensureOpen() { if (closed.get()) throw new IllegalStateException("memory store is closed"); }

    private static ObjectNode writeEvent(MemoryEvent event) {
        ObjectNode node = MAPPER.createObjectNode(); node.put("formatVersion", event.formatVersion());
        node.put("eventId", event.eventId()); node.put("scopeKey", event.scopeKey()); node.put("sequence", event.sequence());
        node.put("time", event.time().toString()); node.put("idempotencyKey", event.idempotencyKey());
        node.put("eventType", event.eventType()); node.put("ignorable", event.ignorable()); node.set("payload", event.payload());
        node.put("previousHash", event.previousHash()); node.put("eventHash", event.eventHash()); return node;
    }
    private static MemoryEvent readEvent(JsonNode node) {
        return MemoryEventFormatConverter.convert(node, node.path("scopeKey").asText(),
                node.path("sequence").asLong(), node.path("previousHash").asText(""));
    }

    private String eventPurpose() { return "event:" + scopeKey; }
    private String projectionPurpose() { return "projection:" + scopeKey; }

    private static MemoryEncryptionProvider plaintextProvider(boolean allowSensitive) {
        if (allowSensitive) throw new IllegalArgumentException(
                "SENSITIVE memory requires a provider-backed encrypted store; plaintext opt-in is forbidden");
        return null;
    }

    private record State(List<MemoryEvent> events, Map<String, MemoryEvent> byIdempotency,
                         MemoryProjection rawProjection, MemoryProjection projection,
                         String lastHash, boolean recoveredTornTail) {}

    @FunctionalInterface public interface CheckedGuard { boolean allowed() throws Exception; }

    public record CompactionResult(String generation, long lastSequence, String lastHash, boolean empty) {}
}
