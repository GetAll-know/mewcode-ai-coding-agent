package com.codepilot.runtime.plugin;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** A reversible, idempotent runtime registration. */
@FunctionalInterface
public interface Registration extends AutoCloseable {

    @Override
    void close() throws Exception;

    static Registration noop() {
        return () -> { };
    }

    static Registration once(CheckedClose action) {
        Objects.requireNonNull(action, "action");
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                action.close();
            }
        };
    }

    @FunctionalInterface
    interface CheckedClose {
        void close() throws Exception;
    }
}
