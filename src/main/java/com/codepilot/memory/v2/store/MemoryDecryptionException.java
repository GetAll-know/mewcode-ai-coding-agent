package com.codepilot.memory.v2.store;

import java.io.IOException;

/** Encrypted durable state cannot be authenticated or decrypted with the configured key provider. */
public final class MemoryDecryptionException extends IOException {
    public MemoryDecryptionException(String message) { super(message); }
    public MemoryDecryptionException(String message, Throwable cause) { super(message, cause); }
}
