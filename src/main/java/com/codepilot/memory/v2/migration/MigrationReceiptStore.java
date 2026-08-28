package com.codepilot.memory.v2.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.store.BoundedFileLock;
import com.codepilot.memory.v2.store.SecureStateDirectory;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Append-only, low-sensitivity migration receipts and rollback observations. */
public final class MigrationReceiptStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SecureStateDirectory directory;
    private final Path path;
    private final Path lockPath;

    public MigrationReceiptStore(Path receiptPath) throws Exception {
        Path requested = Objects.requireNonNull(receiptPath, "receiptPath").toAbsolutePath().normalize();
        if (requested.getParent() == null || requested.getFileName() == null) {
            throw new IllegalArgumentException("migration receipt requires a named file");
        }
        directory = new SecureStateDirectory(requested.getParent());
        path = directory.resolveFile(requested.getFileName().toString());
        lockPath = directory.resolveFile(requested.getFileName() + ".lock");
    }

    public Receipt append(String ruleVersion, int discovered, List<String> sourceHashes,
                          List<String> memoryIds, int rejectedCount, int failureCount) throws Exception {
        Receipt receipt = new Receipt(UUID.randomUUID().toString(), ruleVersion,
                System.currentTimeMillis(), discovered,
                sourceHashes, memoryIds, rejectedCount, failureCount, false, "");
        append(receipt);
        return receipt;
    }

    public Receipt markRolledBack(String receiptId, String actor) throws Exception {
        return BoundedFileLock.execute(lockPath, Duration.ofSeconds(5), () -> {
            var values = load();
            Receipt old = Optional.ofNullable(values.get(receiptId)).orElseThrow(() ->
                    new IllegalArgumentException("unknown migration receipt: " + receiptId));
            if (old.rolledBack()) return old;
            Receipt updated = new Receipt(old.receiptId(), old.ruleVersion(), old.createdAtMillis(),
                    old.discovered(), old.sourceHashes(), old.memoryIds(), old.rejectedCount(),
                    old.failureCount(), true, required(actor, "actor"));
            appendLocked(updated);
            return updated;
        });
    }

    public Optional<Receipt> find(String receiptId) throws Exception {
        return BoundedFileLock.execute(lockPath, Duration.ofSeconds(5),
                () -> Optional.ofNullable(load().get(receiptId)));
    }

    private void append(Receipt receipt) throws Exception {
        BoundedFileLock.execute(lockPath, Duration.ofSeconds(5), () -> {
            appendLocked(receipt);
            return null;
        });
    }

    private void appendLocked(Receipt receipt) throws Exception {
        byte[] bytes = (MAPPER.writeValueAsString(receipt) + "\n").getBytes(StandardCharsets.UTF_8);
        directory.verifyContained(path);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        directory.secureFile(path);
    }

    private Map<String, Receipt> load() throws Exception {
        var values = new LinkedHashMap<String, Receipt>();
        if (!java.nio.file.Files.isRegularFile(path)) return values;
        directory.verifyContained(path);
        int line = 0;
        for (String raw : java.nio.file.Files.readAllLines(path, StandardCharsets.UTF_8)) {
            line++;
            if (raw.isBlank()) continue;
            try {
                Receipt receipt = MAPPER.readValue(raw, Receipt.class);
                Receipt previous = values.put(receipt.receiptId(), receipt);
                if (previous != null && previous.rolledBack() && !receipt.rolledBack()) {
                    throw new IllegalStateException("rollback state regressed");
                }
            } catch (Exception failure) {
                throw new IllegalStateException("invalid migration receipt line " + line, failure);
            }
        }
        return values;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    public record Receipt(String receiptId, String ruleVersion, long createdAtMillis, int discovered,
                          List<String> sourceHashes, List<String> memoryIds, int rejectedCount,
                          int failureCount, boolean rolledBack, String rollbackActor) {
        public Receipt {
            receiptId = required(receiptId, "receiptId");
            ruleVersion = required(ruleVersion, "ruleVersion");
            if (createdAtMillis <= 0 || discovered < 0 || rejectedCount < 0 || failureCount < 0) {
                throw new IllegalArgumentException("migration receipt counts must be non-negative");
            }
            sourceHashes = sourceHashes == null ? List.of() : List.copyOf(sourceHashes);
            memoryIds = memoryIds == null ? List.of() : List.copyOf(memoryIds);
            rollbackActor = rollbackActor == null ? "" : rollbackActor;
            if (rolledBack && rollbackActor.isBlank()) {
                throw new IllegalArgumentException("rollbackActor is required after rollback");
            }
        }
    }
}
