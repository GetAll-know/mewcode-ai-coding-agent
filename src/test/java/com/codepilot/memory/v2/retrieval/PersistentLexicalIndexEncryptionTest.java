package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.AesGcmMemoryEncryptionProvider;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.store.MemoryDecryptionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistentLexicalIndexEncryptionTest {
    @TempDir Path temporary;

    @Test void encryptedIndexAcceptsSensitiveRecordsAndRotatesKeysWithoutChangingSearch() throws Exception {
        Path root = temporary.resolve("encrypted-index");
        SecretKey first = key("202122232425262728292a2b2c2d2e2f");
        SecretKey second = key("303132333435363738393a3b3c3d3e3f");
        MemoryRecord record = record();

        var firstIndex = new PersistentLexicalIndex(root,
                new AesGcmMemoryEncryptionProvider("key-1", Map.of("key-1", first)));
        firstIndex.rebuild(List.of(record), Duration.ofSeconds(2));
        firstIndex.close();

        String stored = Files.readString(root.resolve("lexical-index.json"), StandardCharsets.UTF_8);
        assertTrue(stored.contains("\"keyId\":\"key-1\""));
        assertFalse(stored.contains(record.title()));
        assertFalse(stored.contains(record.content()));
        assertFalse(stored.contains("private-index-token"));

        assertThrows(MemoryDecryptionException.class, () -> new PersistentLexicalIndex(root,
                new AesGcmMemoryEncryptionProvider("key-2", Map.of("key-2", second))).snapshot());

        var rotated = new PersistentLexicalIndex(root,
                new AesGcmMemoryEncryptionProvider("key-2", Map.of("key-1", first, "key-2", second)));
        assertEquals(record.id(), rotated.search(List.of("private-index-token"), filter(record),
                Duration.ofSeconds(1)).hits().getFirst().id());
        rotated.rebuild(List.of(record), Duration.ofSeconds(2));
        rotated.close();

        String rotatedStored = Files.readString(root.resolve("lexical-index.json"), StandardCharsets.UTF_8);
        assertTrue(rotatedStored.contains("\"keyId\":\"key-2\""));
        var currentOnly = new PersistentLexicalIndex(root,
                new AesGcmMemoryEncryptionProvider("key-2", Map.of("key-2", second)));
        assertFalse(currentOnly.requiresRebuild());
    }

    private static PersistentLexicalIndex.IndexFilter filter(MemoryRecord record) {
        return new PersistentLexicalIndex.IndexFilter(Set.of(record.scopeKey()), Set.of(), Set.of(),
                Set.of(MemoryStatus.ACTIVE), Set.of(record.id()), Instant.parse("2026-08-17T01:00:00Z"));
    }

    private static MemoryRecord record() {
        Instant now = Instant.parse("2026-08-17T00:00:00Z");
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000201");
        EvidenceRef evidence = new EvidenceRef("private-evidence", "private-session", List.of(1L),
                "USER", "policy", "model", "evidence-hash", EvidenceStatus.ACTIVE);
        return new MemoryRecord(id, 1, MemoryScope.PROJECT, "profile:p:project:project-a",
                MemoryType.FACT, MemoryStatus.ACTIVE, "Private index title",
                "private-index-token private content", "private-key", .8, .9,
                now, null, now, now, null, 0, List.of(evidence), List.of(),
                Sensitivity.SENSITIVE, "content-hash", Map.of());
    }

    private static SecretKey key(String hexadecimal) {
        return new SecretKeySpec(HexFormat.of().parseHex(hexadecimal), "AES");
    }
}
