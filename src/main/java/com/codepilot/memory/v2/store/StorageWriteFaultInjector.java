package com.codepilot.memory.v2.store;

import java.nio.file.Path;

/** Package-local deterministic fault boundary for durable storage tests. */
@FunctionalInterface
interface StorageWriteFaultInjector {
    void beforeWrite(String stage, Path target) throws Exception;

    static StorageWriteFaultInjector none() { return (stage, target) -> { }; }
}
