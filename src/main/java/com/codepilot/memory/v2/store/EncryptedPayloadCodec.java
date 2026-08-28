package com.codepilot.memory.v2.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.MemoryEncryptionProvider;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/** Authenticated storage wrapper shared by the event store, projections and derived indexes. */
public final class EncryptedPayloadCodec {
    private static final int FORMAT_VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final MemoryEncryptionProvider encryption;

    public EncryptedPayloadCodec(MemoryEncryptionProvider encryption) { this.encryption = encryption; }

    public boolean enabled() { return encryption != null; }

    public byte[] encode(byte[] plaintext, String purpose) throws Exception {
        Objects.requireNonNull(plaintext, "plaintext");
        if (!enabled()) return plaintext;
        String keyId = required(encryption.keyId(), "encryption keyId");
        byte[] ciphertext = encryption.encrypt(plaintext, associatedData(purpose));
        ObjectNode wrapper = MAPPER.createObjectNode();
        wrapper.put("encryptedFormatVersion", FORMAT_VERSION);
        wrapper.put("keyId", keyId);
        wrapper.put("ciphertext", Base64.getEncoder().encodeToString(ciphertext));
        return MAPPER.writeValueAsBytes(wrapper);
    }

    public byte[] decode(byte[] stored, String purpose) throws Exception {
        Objects.requireNonNull(stored, "stored");
        JsonNode wrapper;
        try { wrapper = MAPPER.readTree(stored); }
        catch (Exception ignored) { return stored; }
        if (wrapper == null || !wrapper.has("encryptedFormatVersion")) {
            if (enabled()) throw new MemoryDecryptionException(
                    "plaintext memory state cannot be opened while encryption is enabled");
            return stored;
        }
        if (!enabled()) throw new MemoryDecryptionException("encrypted memory state requires MemoryEncryptionProvider");
        if (wrapper.path("encryptedFormatVersion").asInt(-1) != FORMAT_VERSION
                || !wrapper.path("keyId").isTextual() || !wrapper.path("ciphertext").isTextual()) {
            throw new MemoryDecryptionException("invalid encrypted memory envelope");
        }
        String keyId = wrapper.path("keyId").asText();
        try {
            byte[] ciphertext = Base64.getDecoder().decode(wrapper.path("ciphertext").asText());
            return encryption.decrypt(keyId, ciphertext, associatedData(purpose));
        } catch (Exception failure) {
            throw new MemoryDecryptionException("cannot decrypt memory state with key " + keyId, failure);
        }
    }

    public JsonNode decodeJson(JsonNode stored, String purpose) throws Exception {
        if (stored == null) throw new MemoryDecryptionException("encrypted memory envelope is missing");
        return MAPPER.readTree(decode(MAPPER.writeValueAsBytes(stored), purpose));
    }

    private static byte[] associatedData(String purpose) {
        return ("codepilot-memory-v2:" + required(purpose, "encryption purpose"))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
