package com.codepilot.runtime.plugin;

import java.util.Objects;

/** A capability a plugin promises to provide after activation. */
public record CapabilityOffer(CapabilityKey key, String version, boolean exclusive) {
    public CapabilityOffer {
        Objects.requireNonNull(key, "key");
        version = CapabilityVersion.require(version, "capability version");
    }
}
