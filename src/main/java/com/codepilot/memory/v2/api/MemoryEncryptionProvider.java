package com.codepilot.memory.v2.api;

public interface MemoryEncryptionProvider {
    String keyId();
    byte[] encrypt(byte[] plaintext, byte[] associatedData) throws Exception;
    byte[] decrypt(byte[] ciphertext, byte[] associatedData) throws Exception;

    /**
     * Decrypts data written with a named key. Providers that retain rotated keys override this
     * method and dispatch by {@code encryptedKeyId}; single-key providers fail closed by default.
     */
    default byte[] decrypt(String encryptedKeyId, byte[] ciphertext, byte[] associatedData) throws Exception {
        if (encryptedKeyId == null || !encryptedKeyId.equals(keyId())) {
            throw new IllegalStateException("memory encryption key is unavailable: " + encryptedKeyId);
        }
        return decrypt(ciphertext, associatedData);
    }
}
