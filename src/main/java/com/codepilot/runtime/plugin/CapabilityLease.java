package com.codepilot.runtime.plugin;

/** A bounded in-flight reference to an active capability provider. */
public interface CapabilityLease<T> extends AutoCloseable {
    T service();

    /** Generation of the provider captured by this lease. */
    default long generation() { return 0L; }

    @Override
    void close();
}
