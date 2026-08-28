package com.codepilot.runtime.plugin;

import java.util.Objects;

/** A capability that must be resolved before a plugin can activate. */
public record CapabilityRequirement(
        CapabilityKey key,
        String versionConstraint,
        RequirementKind kind,
        SelectionPolicy selection,
        CapabilityChangePolicy changePolicy
) {
    public CapabilityRequirement(CapabilityKey key, String versionConstraint,
                                 RequirementKind kind, SelectionPolicy selection) {
        this(key, versionConstraint, kind, selection, CapabilityChangePolicy.KEEP_ACTIVE);
    }

    public CapabilityRequirement {
        Objects.requireNonNull(key, "key");
        versionConstraint = CapabilityVersion.normalizeConstraint(versionConstraint);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(changePolicy, "change policy");
        if (kind == RequirementKind.REQUIRED && changePolicy != CapabilityChangePolicy.KEEP_ACTIVE) {
            throw new IllegalArgumentException("required capabilities do not use optional change policy");
        }
    }

    public static CapabilityRequirement required(CapabilityKey key) {
        return new CapabilityRequirement(key, "", RequirementKind.REQUIRED,
                SelectionPolicy.EXACT_QUALIFIER);
    }

    public static CapabilityRequirement optional(CapabilityKey key) {
        return new CapabilityRequirement(key, "", RequirementKind.OPTIONAL,
                SelectionPolicy.EXACT_QUALIFIER);
    }

    public static CapabilityRequirement optionalRestartOnChange(CapabilityKey key) {
        return new CapabilityRequirement(key, "", RequirementKind.OPTIONAL,
                SelectionPolicy.EXACT_QUALIFIER, CapabilityChangePolicy.RESTART_ON_CHANGE);
    }
}
