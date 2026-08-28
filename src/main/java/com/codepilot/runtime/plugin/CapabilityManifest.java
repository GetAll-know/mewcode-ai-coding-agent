package com.codepilot.runtime.plugin;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable capability contract advertised by a plugin. */
public record CapabilityManifest(Set<CapabilityOffer> offers,
                                 Set<CapabilityRequirement> requirements) {
    public CapabilityManifest {
        offers = copyOffers(offers);
        requirements = copyRequirements(requirements);
    }

    public static CapabilityManifest empty() {
        return new CapabilityManifest(Set.of(), Set.of());
    }

    public static CapabilityManifest combine(CapabilityManifest first, CapabilityManifest second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        LinkedHashSet<CapabilityOffer> offers = new LinkedHashSet<>(first.offers());
        offers.addAll(second.offers());
        LinkedHashSet<CapabilityRequirement> requirements = new LinkedHashSet<>(first.requirements());
        requirements.addAll(second.requirements());
        return new CapabilityManifest(offers, requirements);
    }

    /** Converts the old plugin-id contract into a migration-only capability contract. */
    public static CapabilityManifest legacy(PluginDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        CapabilityKey own = new CapabilityKey(LegacyPluginPresence.class, descriptor.id());
        LinkedHashSet<CapabilityOffer> offers = new LinkedHashSet<>();
        offers.add(new CapabilityOffer(own, descriptor.version(), true));
        LinkedHashSet<CapabilityRequirement> requirements = new LinkedHashSet<>();
        descriptor.requires().forEach(value -> requirements.add(legacyRequirement(value, RequirementKind.REQUIRED)));
        descriptor.optional().forEach(value -> requirements.add(legacyRequirement(value, RequirementKind.OPTIONAL)));
        return new CapabilityManifest(offers, requirements);
    }

    private static CapabilityRequirement legacyRequirement(String value, RequirementKind kind) {
        try {
            PluginDependencySpec dependency = PluginDependencySpec.parse(value);
            return new CapabilityRequirement(
                    new CapabilityKey(LegacyPluginPresence.class, dependency.id()),
                    dependency.operator().isBlank() ? "" : dependency.operator() + dependency.requiredVersion(),
                    kind,
                    SelectionPolicy.EXACT_QUALIFIER);
        } catch (PluginLoadException failure) {
            throw new IllegalArgumentException("invalid legacy capability dependency: " + value, failure);
        }
    }

    private static Set<CapabilityOffer> copyOffers(Set<CapabilityOffer> values) {
        LinkedHashMap<CapabilityKey, CapabilityOffer> unique = new LinkedHashMap<>();
        if (values != null) for (CapabilityOffer value : values) {
            Objects.requireNonNull(value, "capability offer");
            if (unique.putIfAbsent(value.key(), value) != null) {
                throw new IllegalArgumentException("duplicate capability offer: " + value.key());
            }
        }
        return Set.copyOf(unique.values());
    }

    private static Set<CapabilityRequirement> copyRequirements(Set<CapabilityRequirement> values) {
        LinkedHashMap<CapabilityKey, CapabilityRequirement> unique = new LinkedHashMap<>();
        if (values != null) for (CapabilityRequirement value : values) {
            Objects.requireNonNull(value, "capability requirement");
            if (unique.putIfAbsent(value.key(), value) != null) {
                throw new IllegalArgumentException("duplicate capability requirement: " + value.key());
            }
        }
        return Set.copyOf(unique.values());
    }
}
