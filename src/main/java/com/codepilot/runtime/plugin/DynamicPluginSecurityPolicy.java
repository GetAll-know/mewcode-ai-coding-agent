package com.codepilot.runtime.plugin;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Host policy for capabilities that ordinary dynamic plugins must not replace. */
public final class DynamicPluginSecurityPolicy {
    private static final Set<String> DEFAULT_PROTECTED_CONTRACTS = Set.of(
            "com.codepilot.permission.PermissionChecker",
            "com.codepilot.runtime.spi.PluginPermissionPolicy",
            "com.codepilot.runtime.spi.SessionFactory",
            "com.codepilot.evolution.governance.SessionDataGovernance",
            "com.codepilot.evolution.governance.SessionTombstoneStore"
    );
    private static final Set<String> DEFAULT_CONTRACT_PREFIXES = Set.of(
            "java.", "javax.", "com.codepilot."
    );

    private final Set<String> protectedContracts;
    private final Set<String> authorizedPluginIds;
    private final Set<String> allowedContractPrefixes;
    private final ClassLoader trustedContractLoader;

    private DynamicPluginSecurityPolicy(Set<String> protectedContracts,
                                        Set<String> authorizedPluginIds,
                                        Set<String> allowedContractPrefixes,
                                        ClassLoader trustedContractLoader) {
        this.protectedContracts = Set.copyOf(protectedContracts);
        this.authorizedPluginIds = Set.copyOf(authorizedPluginIds);
        this.allowedContractPrefixes = Set.copyOf(allowedContractPrefixes);
        this.trustedContractLoader = trustedContractLoader;
    }

    public static DynamicPluginSecurityPolicy defaults() {
        return new DynamicPluginSecurityPolicy(DEFAULT_PROTECTED_CONTRACTS, Set.of(),
                DEFAULT_CONTRACT_PREFIXES, DynamicPluginSecurityPolicy.class.getClassLoader());
    }

    public static DynamicPluginSecurityPolicy of(Collection<Class<?>> protectedContracts,
                                                 Collection<String> authorizedPluginIds) {
        LinkedHashSet<String> contracts = new LinkedHashSet<>();
        if (protectedContracts != null) protectedContracts.forEach(contract ->
                contracts.add(Objects.requireNonNull(contract, "protected contract").getName()));
        LinkedHashSet<String> plugins = new LinkedHashSet<>();
        if (authorizedPluginIds != null) authorizedPluginIds.forEach(pluginId -> {
            if (pluginId == null || pluginId.isBlank()) {
                throw new IllegalArgumentException("authorized plugin id is required");
            }
            plugins.add(pluginId);
        });
        return new DynamicPluginSecurityPolicy(contracts, plugins,
                DEFAULT_CONTRACT_PREFIXES, DynamicPluginSecurityPolicy.class.getClassLoader());
    }

    public DynamicPluginSecurityPolicy authorize(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("authorized plugin id is required");
        }
        LinkedHashSet<String> plugins = new LinkedHashSet<>(authorizedPluginIds);
        plugins.add(pluginId);
        return new DynamicPluginSecurityPolicy(protectedContracts, plugins,
                allowedContractPrefixes, trustedContractLoader);
    }

    public DynamicPluginSecurityPolicy allowContractPrefixes(Collection<String> prefixes) {
        LinkedHashSet<String> allowed = new LinkedHashSet<>(allowedContractPrefixes);
        if (prefixes != null) prefixes.forEach(prefix -> {
            if (prefix == null || prefix.isBlank()) {
                throw new IllegalArgumentException("contract package prefix is required");
            }
            allowed.add(prefix.endsWith(".") ? prefix : prefix + ".");
        });
        return new DynamicPluginSecurityPolicy(protectedContracts, authorizedPluginIds,
                allowed, trustedContractLoader);
    }

    public Set<String> protectedContracts() { return protectedContracts; }

    public Set<String> authorizedPluginIds() { return authorizedPluginIds; }

    public Set<String> allowedContractPrefixes() { return allowedContractPrefixes; }

    boolean permits(String pluginId, CapabilityKey key) {
        return !protectedContracts.contains(key.contract().getName())
                || authorizedPluginIds.contains(pluginId);
    }

    boolean permitsContract(CapabilityKey key) {
        Class<?> contract = key.contract();
        boolean packageAllowed = allowedContractPrefixes.stream()
                .anyMatch(contract.getName()::startsWith);
        if (!packageAllowed) return false;
        ClassLoader loader = contract.getClassLoader();
        if (loader == null) return true;
        for (ClassLoader current = trustedContractLoader; current != null; current = current.getParent()) {
            if (current == loader) return true;
        }
        return false;
    }
}
