package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.governance.ManagementAuditStore;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LegacyMemoryMigratorTest {
    @TempDir Path temporary;

    @Test void previewIsReadOnlyAndConfirmedImportIsIdempotentAndRejectsSensitiveContent() throws Exception {
        Path legacyUser = Files.createDirectories(temporary.resolve("legacy-user"));
        Path legacyProject = Files.createDirectories(temporary.resolve("legacy-project"));
        Path legacyFile = legacyUser.resolve("auto_memory.json");
        Files.writeString(legacyFile, """
                [
                  {"content":"Prefer concise answers", "type":"user"},
                  {"content":"api_key=secret-value-123456789", "type":"user"}
                ]
                """);
        String userKey = "profile:p:user";
        var store = new JsonlMemoryStore(temporary.resolve("v2"), userKey);
        var stores = new ScopedMemoryStore(Map.of(userKey, store));
        var service = new DefaultMemoryService(MemoryConfig.defaults(), stores,
                new MemoryContextService(new LexicalMemoryRetriever(stores), WorkingMemoryReader.empty()),
                Map.of(MemoryScope.USER, userKey),
                Map.of(userKey, new ManagementAuditStore(temporary.resolve("v2"))));
        var migrator = new LegacyMemoryMigrator(service, Map.of(MemoryScope.USER, userKey),
                legacyUser, legacyProject);

        var preview = migrator.preview();
        assertEquals(2, preview.discovered());
        assertEquals(1, preview.rejected().size());
        assertTrue(stores.allCurrent().isEmpty());

        var first = migrator.importAll(true);
        var second = migrator.importAll(true);
        assertEquals(1, stores.allCurrent().size());
        assertEquals(first.importedMemoryIds(), second.importedMemoryIds());
        assertFalse(first.receiptId().isBlank());
        assertTrue(first.validation().complete());
        assertEquals(1, first.validation().verifiedImports());
        assertEquals(0, first.validation().scopeMismatches());
        assertEquals(0, first.validation().hashMismatches());
        assertEquals(0, first.validation().recallFailures());
        assertTrue(second.validation().complete());
        var rollback = migrator.rollback(first.receiptId(), "tester", "rollback-test", true);
        assertTrue(rollback.complete());
        assertEquals(MemoryStatus.RETRACTED, stores.allCurrent().getFirst().status());
        assertTrue(migrator.rollback(first.receiptId(), "tester", "rollback-test", true).complete());
        assertTrue(Files.exists(legacyFile));
        stores.close();
    }
}
