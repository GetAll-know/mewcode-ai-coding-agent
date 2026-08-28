package com.codepilot.memory.v2.api;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/** AES-GCM provider with one write key and a bounded key ring for decrypting rotated data. */
public final class AesGcmMemoryEncryptionProvider implements MemoryEncryptionProvider {
    private static final byte CIPHERTEXT_VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private final String currentKeyId;
    private final Map<String, SecretKey> keys;
    private final SecureRandom random;

    public AesGcmMemoryEncryptionProvider(String currentKeyId, Map<String, SecretKey> keys) {
        this(currentKeyId, keys, new SecureRandom());
    }

    AesGcmMemoryEncryptionProvider(String currentKeyId, Map<String, SecretKey> keys, SecureRandom random) {
        if (currentKeyId == null || currentKeyId.isBlank()) {
            throw new IllegalArgumentException("currentKeyId is required");
        }
        if (keys == null || keys.isEmpty() || !keys.containsKey(currentKeyId)) {
            throw new IllegalArgumentException("key ring must contain the current key");
        }
        LinkedHashMap<String, SecretKey> validated = new LinkedHashMap<>();
        keys.forEach((id, key) -> {
            if (id == null || id.isBlank() || key == null || !"AES".equalsIgnoreCase(key.getAlgorithm())) {
                throw new IllegalArgumentException("key ring contains an invalid AES key");
            }
            int bits = key.getEncoded() == null ? 0 : key.getEncoded().length * 8;
            if (bits != 128 && bits != 192 && bits != 256) {
                throw new IllegalArgumentException("AES key must contain 128, 192 or 256 bits");
            }
            validated.put(id, key);
        });
        this.currentKeyId = currentKeyId;
        this.keys = Map.copyOf(validated);
        this.random = java.util.Objects.requireNonNull(random, "random");
    }

    @Override public String keyId() { return currentKeyId; }

    @Override public byte[] encrypt(byte[] plaintext, byte[] associatedData) throws Exception {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        Cipher cipher = cipher(Cipher.ENCRYPT_MODE, keys.get(currentKeyId), nonce, associatedData);
        byte[] encrypted = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(1 + NONCE_BYTES + encrypted.length)
                .put(CIPHERTEXT_VERSION).put(nonce).put(encrypted).array();
    }

    @Override public byte[] decrypt(byte[] ciphertext, byte[] associatedData) throws Exception {
        return decrypt(currentKeyId, ciphertext, associatedData);
    }

    @Override public byte[] decrypt(String encryptedKeyId, byte[] ciphertext,
                                    byte[] associatedData) throws Exception {
        SecretKey key = keys.get(encryptedKeyId);
        if (key == null) throw new IllegalStateException("memory encryption key is unavailable: " + encryptedKeyId);
        if (ciphertext == null || ciphertext.length <= 1 + NONCE_BYTES
                || ciphertext[0] != CIPHERTEXT_VERSION) {
            throw new IllegalArgumentException("invalid memory ciphertext envelope");
        }
        ByteBuffer input = ByteBuffer.wrap(ciphertext);
        input.get();
        byte[] nonce = new byte[NONCE_BYTES]; input.get(nonce);
        byte[] encrypted = new byte[input.remaining()]; input.get(encrypted);
        return cipher(Cipher.DECRYPT_MODE, key, nonce, associatedData).doFinal(encrypted);
    }

    private static Cipher cipher(int mode, SecretKey key, byte[] nonce,
                                 byte[] associatedData) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        if (associatedData != null && associatedData.length > 0) cipher.updateAAD(associatedData);
        return cipher;
    }
}
