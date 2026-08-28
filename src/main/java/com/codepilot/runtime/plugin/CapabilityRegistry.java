package com.codepilot.runtime.plugin;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable capability directory view. It describes ownership only; service
 * instance lifetime remains owned by the plugin registration layer.
 */
public final class CapabilityRegistry {
    private final long snapshotVersion;
    private final Map<CapabilityKey, List<CapabilityProvider>> providers;

    CapabilityRegistry(long snapshotVersion, Map<CapabilityKey, List<CapabilityProvider>> providers) {
        if (snapshotVersion < 0) throw new IllegalArgumentException("snapshot version must be non-negative");
        this.snapshotVersion = snapshotVersion;
        LinkedHashMap<CapabilityKey, List<CapabilityProvider>> copy = new LinkedHashMap<>();
        if (providers != null) providers.forEach((key, value) -> copy.put(
                Objects.requireNonNull(key, "capability key"), List.copyOf(value)));
        this.providers = Map.copyOf(copy);
    }

    public long snapshotVersion() { return snapshotVersion; }

    public Map<CapabilityKey, List<CapabilityProvider>> providers() { return providers; }

    public List<CapabilityProvider> candidates(CapabilityKey key) {
        return providers.getOrDefault(Objects.requireNonNull(key, "capability key"), List.of());
    }

    public List<CapabilityProvider> candidates(CapabilityRequirement requirement) {
        Objects.requireNonNull(requirement, "requirement");
        return providers.values().stream().flatMap(Collection::stream)
                .filter(provider -> matches(requirement, provider.offer()))
                .sorted(Comparator.comparing(CapabilityProvider::pluginId)
                        .thenComparing(provider -> provider.offer().version(), CapabilityVersion::compare)
                        .thenComparing(provider -> provider.offer().key().qualifier()))
                .toList();
    }

    public List<CapabilityProvider> candidates(CapabilityRequirement requirement,
                                               ServiceScope consumerScope) {
        Objects.requireNonNull(consumerScope, "consumer scope");
        List<CapabilityProvider> visible = candidates(requirement).stream()
                .filter(provider -> scopeDistance(provider.scope(), consumerScope) >= 0).toList();
        return nearestScope(visible, consumerScope);
    }

    /** Returns key-compatible candidates even when their versions do not satisfy the requirement. */
    public List<CapabilityProvider> candidatesIgnoringVersion(CapabilityRequirement requirement) {
        Objects.requireNonNull(requirement, "requirement");
        return providers.values().stream().flatMap(Collection::stream)
                .filter(provider -> matchesKey(requirement, provider.offer()))
                .sorted(Comparator.comparing(CapabilityProvider::pluginId)
                        .thenComparing(provider -> provider.offer().version(), CapabilityVersion::compare)
                        .thenComparing(provider -> provider.offer().key().qualifier()))
                .toList();
    }

    public List<CapabilityProvider> candidatesIgnoringVersion(CapabilityRequirement requirement,
                                                              ServiceScope consumerScope) {
        Objects.requireNonNull(consumerScope, "consumer scope");
        List<CapabilityProvider> visible = candidatesIgnoringVersion(requirement).stream()
                .filter(provider -> scopeDistance(provider.scope(), consumerScope) >= 0).toList();
        return nearestScope(visible, consumerScope);
    }

    /**
     * Resolves a requirement against this immutable snapshot. The returned list
     * is stable and contains metadata only; callers acquire the service through
     * the runtime lease API.
     */
    public List<CapabilityProvider> select(CapabilityRequirement requirement,
                                            Collection<String> preferredPluginIds) {
        return select(requirement, preferredPluginIds, null);
    }

    public List<CapabilityProvider> select(CapabilityRequirement requirement,
                                           Collection<String> preferredPluginIds,
                                           ServiceScope consumerScope) {
        Objects.requireNonNull(requirement, "requirement");
        List<CapabilityProvider> matching = new ArrayList<>();
        providers.values().stream().flatMap(Collection::stream)
                .filter(provider -> matches(requirement, provider.offer()))
                .forEach(matching::add);
        if (consumerScope != null) {
            matching.removeIf(provider -> scopeDistance(provider.scope(), consumerScope) < 0);
            matching = new ArrayList<>(nearestScope(matching, consumerScope));
        }
        Comparator<CapabilityProvider> versionOrder = Comparator
                .comparing((CapabilityProvider provider) -> provider.offer().version(),
                        (left, right) -> CapabilityVersion.compare(right, left));
        Comparator<CapabilityProvider> stableOrder = versionOrder
                .thenComparing(provider -> provider.pluginId())
                .thenComparing(provider -> provider.offer().key().qualifier());
        matching.sort(stableOrder);
        if (matching.isEmpty()) return List.of();
        return switch (requirement.selection()) {
            case ALL -> List.copyOf(matching.stream()
                    .sorted(Comparator.comparing(CapabilityProvider::pluginId)
                            .thenComparing(provider -> provider.offer().version(),
                                    CapabilityVersion::compare)
                            .thenComparing(provider -> provider.offer().key().qualifier()))
                    .toList());
            case EXACT_QUALIFIER -> unique(matching, requirement);
            case HIGHEST_COMPATIBLE_VERSION -> uniqueHighest(matching, versionOrder, requirement);
            case PREFERRED_THEN_VERSION -> preferred(matching, versionOrder, preferredPluginIds, requirement);
        };
    }

    private static List<CapabilityProvider> nearestScope(List<CapabilityProvider> providers,
                                                         ServiceScope consumerScope) {
        if (providers.isEmpty()) return List.of();
        int nearest = providers.stream().mapToInt(provider ->
                scopeDistance(provider.scope(), consumerScope)).min().orElseThrow();
        return providers.stream().filter(provider ->
                scopeDistance(provider.scope(), consumerScope) == nearest).toList();
    }

    private static int scopeDistance(ServiceScope providerScope, ServiceScope consumerScope) {
        int distance = 0;
        for (ServiceScope current = consumerScope; current != null; current = current.parent()) {
            if (current.equals(providerScope)) return distance;
            distance++;
        }
        return -1;
    }

    private static boolean matches(CapabilityRequirement requirement, CapabilityOffer offer) {
        return matchesKey(requirement, offer)
                && CapabilityVersion.matches(offer.version(), requirement.versionConstraint());
    }

    private static boolean matchesKey(CapabilityRequirement requirement, CapabilityOffer offer) {
        if (requirement.key().contract() != offer.key().contract()) return false;
        if (requirement.selection() == SelectionPolicy.EXACT_QUALIFIER
                || !requirement.key().qualifier().isBlank()) {
            if (!requirement.key().qualifier().equals(offer.key().qualifier())) return false;
        }
        return true;
    }

    private static List<CapabilityProvider> unique(List<CapabilityProvider> matching,
                                                   CapabilityRequirement requirement) {
        if (matching.size() > 1) throw ambiguous(requirement, matching);
        return List.copyOf(matching);
    }

    private static List<CapabilityProvider> uniqueHighest(List<CapabilityProvider> matching,
                                                          Comparator<CapabilityProvider> order,
                                                          CapabilityRequirement requirement) {
        CapabilityProvider first = matching.getFirst();
        List<CapabilityProvider> highest = matching.stream()
                .filter(item -> CapabilityVersion.compare(item.offer().version(),
                        first.offer().version()) == 0).toList();
        if (highest.size() > 1) throw ambiguous(requirement, highest);
        return List.of(first);
    }

    private static List<CapabilityProvider> preferred(List<CapabilityProvider> matching,
                                                      Comparator<CapabilityProvider> versionOrder,
                                                      Collection<String> preferredPluginIds,
                                                      CapabilityRequirement requirement) {
        List<String> preferences = preferredPluginIds == null ? List.of()
                : preferredPluginIds.stream().filter(Objects::nonNull).toList();
        for (String preferred : preferences) {
            List<CapabilityProvider> selected = matching.stream()
                    .filter(item -> item.pluginId().equals(preferred)).toList();
            if (!selected.isEmpty()) return uniqueHighest(selected, versionOrder, requirement);
        }
        return uniqueHighest(matching, versionOrder, requirement);
    }

    private static IllegalStateException ambiguous(CapabilityRequirement requirement,
                                                    List<CapabilityProvider> candidates) {
        return new IllegalStateException("ambiguous capability '" + requirement.key()
                + "' candidates=" + candidates.stream().map(CapabilityProvider::pluginId).toList());
    }
}
