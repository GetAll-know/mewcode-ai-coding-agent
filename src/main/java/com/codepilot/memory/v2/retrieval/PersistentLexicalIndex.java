package com.codepilot.memory.v2.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryEncryptionProvider;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryStore;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.store.BoundedFileLock;
import com.codepilot.memory.v2.store.EncryptedPayloadCodec;
import com.codepilot.memory.v2.store.MemoryDecryptionException;
import com.codepilot.memory.v2.store.SecureStateDirectory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Versioned local lexical index. It is derived data: current projection remains authoritative.
 * The index contains token statistics and bounded metadata, never memory title/content.
 */
public final class PersistentLexicalIndex implements AutoCloseable {
    public static final String VERSION = "lexical-index-v2";
    private static final int FORMAT_VERSION = 2;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path indexPath;
    private final Path lockPath;
    private final Duration lockTimeout;
    private final DeterministicTokenizer tokenizer;
    private final EncryptedPayloadCodec encryptedPayloads;
    private volatile boolean closed;

    public PersistentLexicalIndex(Path stateRoot) throws Exception {
        this(stateRoot, Duration.ofSeconds(5), new DeterministicTokenizer(), null);
    }

    public PersistentLexicalIndex(Path stateRoot, MemoryEncryptionProvider encryption) throws Exception {
        this(stateRoot, Duration.ofSeconds(5), new DeterministicTokenizer(), encryption);
    }

    public PersistentLexicalIndex(Path stateRoot, Duration lockTimeout,
                                  DeterministicTokenizer tokenizer) throws Exception {
        this(stateRoot, lockTimeout, tokenizer, null);
    }

    public PersistentLexicalIndex(Path stateRoot, Duration lockTimeout,
                                  DeterministicTokenizer tokenizer,
                                  MemoryEncryptionProvider encryption) throws Exception {
        directory = new SecureStateDirectory(Objects.requireNonNull(stateRoot, "stateRoot"));
        this.lockTimeout = Objects.requireNonNull(lockTimeout, "lockTimeout");
        if (lockTimeout.isZero() || lockTimeout.isNegative()) {
            throw new IllegalArgumentException("lockTimeout must be positive");
        }
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer");
        this.encryptedPayloads = new EncryptedPayloadCodec(encryption);
        indexPath = directory.resolveFile("lexical-index.json");
        lockPath = directory.resolveFile("lexical-index.lock");
    }

    public String version() { return VERSION + "/" + DeterministicTokenizer.VERSION; }

    public Snapshot snapshot() throws Exception {
        ensureOpen();
        return withLock(this::readSnapshot);
    }

    /** Rebuilds from the complete current projection and atomically replaces the index. */
    public RebuildResult rebuild(MemoryStore store, Duration deadline) throws Exception {
        Objects.requireNonNull(store, "store");
        return rebuild(store.allCurrent(), deadline);
    }

    public RebuildResult rebuild(Collection<MemoryRecord> records, Duration deadline) throws Exception {
        ensureOpen();
        Objects.requireNonNull(records, "records");
        long started = System.nanoTime();
        List<IndexedDocument> documents = new ArrayList<>();
        for (MemoryRecord record : records) {
            checkDeadline(started, deadline);
            documents.add(index(record));
        }
        documents.sort(Comparator.comparing(document -> document.id().toString()));
        String checksum = checksum(documents);
        Snapshot next = new Snapshot(VERSION, DeterministicTokenizer.VERSION, documents, checksum,
                projectionFingerprint(records), "");
        withLock(() -> { writeSnapshot(next); return null; });
        return new RebuildResult(documents.size(), checksum, version());
    }

    /** Searches only the derived index; callers must intersect IDs with the current projection. */
    public SearchResult search(Collection<String> queryTokens, IndexFilter filter,
                               Duration deadline) throws Exception {
        ensureOpen();
        Objects.requireNonNull(queryTokens, "queryTokens");
        Objects.requireNonNull(filter, "filter");
        long started = System.nanoTime();
        Snapshot loaded = snapshot();
        if (loaded.rebuildRequired()) return new SearchResult(List.of(), "index-corrupt");
        List<String> tokens = queryTokens.stream().filter(Objects::nonNull)
                .map(tokenizer::normalize).filter(value -> !value.isBlank())
                .map(PersistentLexicalIndex::tokenKey).toList();
        if (tokens.isEmpty()) return new SearchResult(List.of(), "");
        List<IndexedDocument> eligibleDocuments = loaded.documents().stream()
                .filter(filter::accepts).toList();
        Map<String, Integer> queryFrequency = frequency(tokens);
        Map<String, Long> documentFrequency = new HashMap<>();
        for (IndexedDocument document : eligibleDocuments) {
            checkDeadline(started, deadline);
            document.tokens().keySet().forEach(token -> documentFrequency.merge(token, 1L, Long::sum));
        }
        double averageLength = eligibleDocuments.stream()
                .mapToInt(document -> document.tokens().values().stream().mapToInt(Integer::intValue).sum())
                .average().orElse(1);
        List<SearchHit> hits = new ArrayList<>();
        for (IndexedDocument document : eligibleDocuments) {
            checkDeadline(started, deadline);
            int length = document.tokens().values().stream().mapToInt(Integer::intValue).sum();
            double score = 0;
            for (Map.Entry<String, Integer> term : queryFrequency.entrySet()) {
                int frequency = document.tokens().getOrDefault(term.getKey(), 0);
                if (frequency == 0) continue;
                long df = documentFrequency.getOrDefault(term.getKey(), 0L);
                double idf = Math.log(1 + (eligibleDocuments.size() - df + 0.5) / (df + 0.5));
                double denominator = frequency + RetrievalPolicy.BM25_K1 * (1 - RetrievalPolicy.BM25_B
                        + RetrievalPolicy.BM25_B * length / Math.max(1, averageLength));
                score += idf * frequency * (RetrievalPolicy.BM25_K1 + 1) / denominator;
            }
            if (score > 0) hits.add(new SearchHit(document.id(), score, document.scopeKey(), document.status()));
        }
        hits.sort(Comparator.comparingDouble(SearchHit::score).reversed()
                .thenComparing(hit -> hit.id().toString()));
        return new SearchResult(List.copyOf(hits), "");
    }

    public boolean requiresRebuild() throws Exception {
        return snapshot().rebuildRequired();
    }

    public boolean matchesProjection(Collection<MemoryRecord> records) throws Exception {
        Objects.requireNonNull(records, "records");
        Snapshot loaded = snapshot();
        return !loaded.rebuildRequired()
                && loaded.projectionFingerprint().equals(projectionFingerprint(records));
    }

    public boolean isClosed() { return closed; }

    @Override public void close() { closed = true; }

    private IndexedDocument index(MemoryRecord record) {
        Objects.requireNonNull(record, "record");
        if (record.sensitivity() == Sensitivity.SECRET
                || record.sensitivity() == Sensitivity.SENSITIVE && !encryptedPayloads.enabled()) {
            throw new IllegalArgumentException("sensitive memory cannot enter an unencrypted lexical index");
        }
        Map<String, Integer> tokens = frequency(tokenizer.tokenize(
                record.title() + " " + record.content() + " " + record.normalizedKey()).stream()
                .map(PersistentLexicalIndex::tokenKey).toList());
        return new IndexedDocument(record.id(), record.revision(), record.scope(), record.scopeKey(), record.type(),
                record.status(), record.sensitivity(), record.validFrom(), record.validUntil(),
                record.contentHash(), tokens);
    }

    private Snapshot readSnapshot() throws Exception {
        if (!Files.isRegularFile(indexPath)) return Snapshot.empty(VERSION, DeterministicTokenizer.VERSION, "index-missing");
        try {
            JsonNode root = MAPPER.readTree(encryptedPayloads.decode(
                    Files.readAllBytes(indexPath), "lexical-index"));
            if (root.path("formatVersion").asInt(-1) != FORMAT_VERSION
                    || !VERSION.equals(root.path("indexVersion").asText())
                    || !DeterministicTokenizer.VERSION.equals(root.path("tokenizerVersion").asText())
                    || !root.path("documents").isArray()) {
                return Snapshot.empty(VERSION, DeterministicTokenizer.VERSION, "index-version-mismatch");
            }
            List<IndexedDocument> documents = new ArrayList<>();
            for (JsonNode node : root.path("documents")) documents.add(readDocument(node));
            String expected = root.path("checksum").asText("");
            if (!expected.equals(checksum(documents))) return Snapshot.empty(VERSION, DeterministicTokenizer.VERSION, "index-checksum-mismatch");
            return new Snapshot(VERSION, DeterministicTokenizer.VERSION, documents, expected,
                    root.path("projectionFingerprint").asText(""), "");
        } catch (MemoryDecryptionException failure) {
            throw failure;
        } catch (Exception failure) {
            return Snapshot.empty(VERSION, DeterministicTokenizer.VERSION, "index-corrupt");
        }
    }

    private void writeSnapshot(Snapshot snapshot) throws Exception {
        directory.verifyContained(indexPath);
        ObjectNode root = MAPPER.createObjectNode();
        root.put("formatVersion", FORMAT_VERSION);
        root.put("indexVersion", snapshot.indexVersion());
        root.put("tokenizerVersion", snapshot.tokenizerVersion());
        root.put("checksum", snapshot.checksum());
        root.put("projectionFingerprint", snapshot.projectionFingerprint());
        ArrayNode documents = root.putArray("documents");
        snapshot.documents().forEach(document -> documents.add(writeDocument(document)));
        byte[] bytes = encryptedPayloads.encode(MAPPER.writeValueAsBytes(root), "lexical-index");
        Path temporary = Files.createTempFile(directory.root(), "lexical-index-", ".tmp");
        try {
            directory.secureFile(temporary);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            directory.verifyContained(temporary);
            directory.verifyContained(indexPath);
            Files.move(temporary, indexPath, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            directory.secureFile(indexPath);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static ObjectNode writeDocument(IndexedDocument document) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", document.id().toString()); node.put("revision", document.revision());
        node.put("scope", document.scope().name());
        node.put("scopeKey", document.scopeKey()); node.put("type", document.type().name());
        node.put("status", document.status().name()); node.put("sensitivity", document.sensitivity().name());
        node.put("validFrom", document.validFrom().toString());
        if (document.validUntil() == null) node.putNull("validUntil"); else node.put("validUntil", document.validUntil().toString());
        node.put("contentHash", document.contentHash());
        ObjectNode tokens = node.putObject("tokens");
        document.tokens().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> tokens.put(entry.getKey(), entry.getValue()));
        return node;
    }

    private static IndexedDocument readDocument(JsonNode node) {
        UUID id = UUID.fromString(node.path("id").asText());
        Map<String, Integer> tokens = new LinkedHashMap<>();
        node.path("tokens").fields().forEachRemaining(entry -> tokens.put(entry.getKey(), entry.getValue().asInt()));
        return new IndexedDocument(id, node.path("revision").asLong(),
                MemoryScope.valueOf(node.path("scope").asText()), node.path("scopeKey").asText(),
                MemoryType.valueOf(node.path("type").asText()), MemoryStatus.valueOf(node.path("status").asText()),
                Sensitivity.valueOf(node.path("sensitivity").asText()), Instant.parse(node.path("validFrom").asText()),
                node.path("validUntil").isNull() ? null : Instant.parse(node.path("validUntil").asText()),
                node.path("contentHash").asText(), Map.copyOf(tokens));
    }

    private String checksum(List<IndexedDocument> documents) throws Exception {
        StringBuilder canonical = new StringBuilder();
        for (IndexedDocument document : documents.stream()
                .sorted(Comparator.comparing(value -> value.id().toString())).toList()) {
            canonical.append(MAPPER.writeValueAsString(writeDocument(document))).append('\n');
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private String projectionFingerprint(Collection<MemoryRecord> records) throws Exception {
        StringBuilder canonical = new StringBuilder();
        for (MemoryRecord record : records.stream()
                .sorted(Comparator.comparing(value -> value.id().toString())).toList()) {
            canonical.append(record.id()).append('|').append(record.revision()).append('|')
                    .append(record.scopeKey()).append('|').append(record.status()).append('|')
                    .append(record.sensitivity()).append('|').append(record.contentHash()).append('|')
                    .append(record.validFrom()).append('|').append(record.validUntil()).append('\n');
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static Map<String, Integer> frequency(Collection<String> tokens) {
        Map<String, Integer> result = new HashMap<>();
        tokens.forEach(token -> result.merge(token, 1, Integer::sum));
        return result;
    }

    private static String tokenKey(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("cannot fingerprint lexical token", failure);
        }
    }

    private static void checkDeadline(long started, Duration deadline) {
        if (deadline == null || deadline.isNegative()) throw new IllegalArgumentException("deadline is required");
        if (System.nanoTime() - started >= deadline.toNanos()) throw new IndexDeadlineExceededException();
    }

    private void ensureOpen() { if (closed) throw new IllegalStateException("lexical index is closed"); }

    private <T> T withLock(BoundedFileLock.CheckedSupplier<T> operation) throws Exception {
        return BoundedFileLock.execute(lockPath, lockTimeout, operation);
    }

    public record Snapshot(String indexVersion, String tokenizerVersion,
                           List<IndexedDocument> documents, String checksum,
                           String projectionFingerprint, String degradedReason) {
        public Snapshot {
            documents = documents == null ? List.of() : List.copyOf(documents);
            checksum = checksum == null ? "" : checksum;
            projectionFingerprint = projectionFingerprint == null ? "" : projectionFingerprint;
            degradedReason = degradedReason == null ? "" : degradedReason;
        }
        public boolean rebuildRequired() { return !degradedReason.isBlank(); }
        static Snapshot empty(String indexVersion, String tokenizerVersion, String reason) {
            return new Snapshot(indexVersion, tokenizerVersion, List.of(), "", "", reason);
        }
    }

    public record IndexedDocument(UUID id, long revision, MemoryScope scope, String scopeKey, MemoryType type,
                                  MemoryStatus status, Sensitivity sensitivity, Instant validFrom,
                                  Instant validUntil, String contentHash, Map<String, Integer> tokens) {
        public IndexedDocument {
            Objects.requireNonNull(id); Objects.requireNonNull(scope); Objects.requireNonNull(type);
            Objects.requireNonNull(status); Objects.requireNonNull(sensitivity);
            tokens = tokens == null ? Map.of() : Map.copyOf(tokens);
        }
    }

    public record IndexFilter(Set<String> scopeKeys, Set<MemoryScope> scopes,
                              Set<MemoryType> types, Set<MemoryStatus> statuses,
                              Set<UUID> allowedIds, Instant now) {
        public IndexFilter {
            scopeKeys = scopeKeys == null ? Set.of() : Set.copyOf(scopeKeys);
            scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
            types = types == null ? Set.of() : Set.copyOf(types);
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
            allowedIds = allowedIds == null ? Set.of() : Set.copyOf(allowedIds);
            now = now == null ? Instant.now() : now;
        }
        boolean accepts(IndexedDocument document) {
            return (scopeKeys.isEmpty() || scopeKeys.contains(document.scopeKey()))
                    && (scopes.isEmpty() || scopes.contains(document.scope()))
                    && (types.isEmpty() || types.contains(document.type()))
                    && (statuses.isEmpty() || statuses.contains(document.status()))
                    && allowedIds.contains(document.id())
                    && !document.validFrom().isAfter(now)
                    && (document.validUntil() == null || document.validUntil().isAfter(now));
        }
    }

    public record SearchHit(UUID id, double score, String scopeKey, MemoryStatus status) { }
    public record SearchResult(List<SearchHit> hits, String degradedReason) {
        public SearchResult { hits = hits == null ? List.of() : List.copyOf(hits); degradedReason = degradedReason == null ? "" : degradedReason; }
    }
    public record RebuildResult(int documentCount, String checksum, String indexVersion) { }
    public static final class IndexDeadlineExceededException extends RuntimeException { }
}
