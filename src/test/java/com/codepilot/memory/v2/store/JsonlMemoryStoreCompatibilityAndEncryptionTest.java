package com.codepilot.memory.v2.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.AesGcmMemoryEncryptionProvider;
import com.codepilot.memory.v2.api.MemoryEncryptionProvider;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.memory.v2.model.MemoryEventPayloads;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonlMemoryStoreCompatibilityAndEncryptionTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @TempDir Path temporary;

    @Test void replaysFixedLegacyFormatAndContinuesTheCurrentHashChain() throws Exception {
        Path root = temporary.resolve("legacy");
        Files.createDirectories(root);
        Files.writeString(root.resolve("events.jsonl"), legacyEvent(true) + "\n", StandardCharsets.UTF_8);

        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope")) {
            assertEquals(1, store.lastSequence());
            store.appendEvent("current-2", "AnotherFutureObservation", true,
                    MAPPER.createObjectNode().put("value", 2), Instant.parse("2026-08-17T00:01:00Z"));
            assertEquals(2, store.lastSequence());
            assertFalse(store.lastHash().isBlank());
        }

        try (JsonlMemoryStore replayed = new JsonlMemoryStore(root, "scope")) {
            assertEquals(2, replayed.lastSequence());
        }
    }

    @Test void rejectsUnknownRequiredLegacyEvent() throws Exception {
        Path root = temporary.resolve("legacy-required");
        Files.createDirectories(root);
        Files.writeString(root.resolve("events.jsonl"), legacyEvent(false) + "\n", StandardCharsets.UTF_8);

        assertThrows(MemoryStoreCorruptionException.class, () -> new JsonlMemoryStore(root, "scope"));
    }

    @Test void encryptsEventProjectionAndEvidenceAndSupportsKeyRotation() throws Exception {
        Path root = temporary.resolve("encrypted-store");
        SecretKey first = key("000102030405060708090a0b0c0d0e0f");
        SecretKey second = key("101112131415161718191a1b1c1d1e1f");
        MemoryEncryptionProvider firstProvider = provider("key-1", Map.of("key-1", first));
        var record = JsonlMemoryStoreTest.record(Sensitivity.SENSITIVE,
                List.of(JsonlMemoryStoreTest.evidence("evidence-private", "session-private")));

        try (JsonlMemoryStore store = encryptedStore(root, firstProvider)) {
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
        }

        String firstEvents = Files.readString(root.resolve("events.jsonl"), StandardCharsets.UTF_8);
        String firstProjection = Files.readString(root.resolve("projection.json"), StandardCharsets.UTF_8);
        assertProtected(firstEvents, "The project uses Java 21", "evidence-private", "session-private");
        assertProtected(firstProjection, "The project uses Java 21", "evidence-private", "session-private");
        assertTrue(firstEvents.contains("\"keyId\":\"key-1\""));

        MemoryEncryptionProvider rotated = provider("key-2", Map.of("key-1", first, "key-2", second));
        try (JsonlMemoryStore store = encryptedStore(root, rotated)) {
            assertEquals(1, store.allCurrent().size());
            store.appendEvent("activate", MemoryEventTypes.ACTIVATED, false,
                    MemoryEventPayloads.memory(record.id()), Instant.now());
            assertEquals(MemoryStatus.ACTIVE, store.allCurrent().getFirst().status());
            store.compact();
        }

        String generation = MAPPER.readTree(Files.readAllBytes(root.resolve("generation.json")))
                .path("generation").asText();
        String compactedEvents = Files.readString(
                root.resolve("generations").resolve(generation).resolve("events.jsonl"), StandardCharsets.UTF_8);
        String snapshot = Files.readString(
                root.resolve("generations").resolve(generation).resolve("snapshot.json"), StandardCharsets.UTF_8);
        assertTrue(compactedEvents.contains("\"keyId\":\"key-1\""));
        assertTrue(compactedEvents.contains("\"keyId\":\"key-2\""));
        assertProtected(snapshot, "The project uses Java 21", "evidence-private", "session-private");

        MemoryEncryptionProvider missingOldKey = provider("key-2", Map.of("key-2", second));
        assertThrows(MemoryDecryptionException.class, () -> encryptedStore(root, missingOldKey));
    }

    @Test void encryptedModeFailsClosedForAnExistingPlaintextEventStore() throws Exception {
        Path root = temporary.resolve("plaintext-upgrade-required");
        var record = JsonlMemoryStoreTest.record(Sensitivity.INTERNAL,
                List.of(JsonlMemoryStoreTest.evidence("e", "s")));
        try (JsonlMemoryStore plaintext = new JsonlMemoryStore(root, "scope")) {
            plaintext.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
        }

        MemoryEncryptionProvider encryption = provider("key-1", Map.of(
                "key-1", key("404142434445464748494a4b4c4d4e4f")));
        assertThrows(MemoryDecryptionException.class, () -> encryptedStore(root, encryption));
    }

    @Test void eventAppendFailureLeavesNoPartialEventAndRetrySucceeds() throws Exception {
        Path root = temporary.resolve("append-failure");
        AtomicBoolean failOnce = new AtomicBoolean(true);
        StorageWriteFaultInjector faults = (stage, target) -> {
            if (stage.equals("event-append") && failOnce.getAndSet(false)) throw new IOException("disk-full");
        };
        var record = JsonlMemoryStoreTest.record(Sensitivity.INTERNAL,
                List.of(JsonlMemoryStoreTest.evidence("e", "s")));

        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope", Duration.ofSeconds(5),
                null, DeletedSessionSource.empty(), faults)) {
            assertThrows(IOException.class, () -> store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED,
                    false, MemoryEventPayloads.created(record), Instant.now()));
            assertEquals(0, store.lastSequence());
            store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now());
            assertEquals(1, store.lastSequence());
        }
    }

    @Test void projectionWriteFailureRecoversFromDurableEventThroughIdempotentRetry() throws Exception {
        Path root = temporary.resolve("projection-failure");
        AtomicInteger projectionWrites = new AtomicInteger();
        StorageWriteFaultInjector faults = (stage, target) -> {
            if (stage.equals("projection-replace") && projectionWrites.incrementAndGet() == 2) {
                throw new IOException("projection-disk-failure");
            }
        };
        var record = JsonlMemoryStoreTest.record(Sensitivity.INTERNAL,
                List.of(JsonlMemoryStoreTest.evidence("e", "s")));

        try (JsonlMemoryStore store = new JsonlMemoryStore(root, "scope", Duration.ofSeconds(5),
                null, DeletedSessionSource.empty(), faults)) {
            assertThrows(IOException.class, () -> store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED,
                    false, MemoryEventPayloads.created(record), Instant.now()));
            assertEquals(1, store.lastSequence(), "the event was durable before the projection failed");
            assertTrue(store.appendEvent("create", MemoryEventTypes.CANDIDATE_CREATED, false,
                    MemoryEventPayloads.created(record), Instant.now()).duplicate());
            assertEquals(1, store.allCurrent().size());
        }
    }

    private static JsonlMemoryStore encryptedStore(Path root, MemoryEncryptionProvider provider) throws Exception {
        return new JsonlMemoryStore(root, "scope", Duration.ofSeconds(5), provider, DeletedSessionSource.empty());
    }

    private static AesGcmMemoryEncryptionProvider provider(String current, Map<String, SecretKey> keys) {
        return new AesGcmMemoryEncryptionProvider(current, keys);
    }

    private static SecretKey key(String hexadecimal) {
        return new SecretKeySpec(HexFormat.of().parseHex(hexadecimal), "AES");
    }

    private static void assertProtected(String stored, String... secrets) {
        for (String secret : secrets) assertFalse(stored.contains(secret), "plaintext leaked: " + secret);
        assertTrue(stored.contains("ciphertext"));
    }

    private static String legacyEvent(boolean optional) {
        return """
                {"formatVersion":0,
                 "eventId":"11111111-1111-1111-1111-111111111111",
                 "scopeKey":"scope",
                 "sequence":1,
                 "timestamp":"2026-08-17T00:00:00Z",
                 "idempotencyKey":"legacy-1",
                 "type":"FutureObservation",
                 "optional":%s,
                 "data":{"value":"fixed-sample"}}
                """.formatted(optional).replace("\r", "").replace("\n", "");
    }
}
