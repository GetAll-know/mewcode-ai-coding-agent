package com.codepilot.runtime.plugin;

import java.util.Objects;

/** Dynamic capability lookup that does not retain a provider instance across swaps. */
public final class CapabilityRef<T> {
    private final DynamicPluginManager manager;
    private final CapabilityKey key;

    CapabilityRef(DynamicPluginManager manager, CapabilityKey key) {
        this.manager = Objects.requireNonNull(manager, "manager");
        this.key = Objects.requireNonNull(key, "key");
    }

    public CapabilityKey key() { return key; }

    public CapabilityLease<T> acquire() throws Exception {
        return manager.acquire(key);
    }
}
