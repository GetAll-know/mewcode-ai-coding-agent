package com.codepilot.memory.v2.store;

import java.io.IOException;

public final class MemoryStoreCorruptionException extends IOException {
    public MemoryStoreCorruptionException(String message) { super(message); }
    public MemoryStoreCorruptionException(String message, Throwable cause) { super(message, cause); }
}
