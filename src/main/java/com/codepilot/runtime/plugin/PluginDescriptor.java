package com.codepilot.runtime.plugin;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public record PluginDescriptor(
        String id,
        String version,
        Set<String> requires,
        Set<String> optional,
        Set<ScopeType> scopeSupport,
        Class<?> configType
) {
    public PluginDescriptor {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("plugin id is required");
        if (version == null || version.isBlank()) throw new IllegalArgumentException("plugin version is required");
        requires = immutableCopy(requires);
        optional = immutableCopy(optional);
        scopeSupport = scopeSupport == null || scopeSupport.isEmpty()
                ? Set.of(ScopeType.GLOBAL)
                : Set.copyOf(scopeSupport);
        configType = configType == null ? Void.class : configType;
        if (requires.stream().map(PluginDescriptor::dependencyId).anyMatch(id::equals)
                || optional.stream().map(PluginDescriptor::dependencyId).anyMatch(id::equals)) {
            throw new IllegalArgumentException("plugin cannot depend on itself: " + id);
        }
    }

    public static PluginDescriptor of(String id, String version) {
        return new PluginDescriptor(id, version, Set.of(), Set.of(),
                Set.of(ScopeType.GLOBAL), Void.class);
    }

    private static Set<String> immutableCopy(Set<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("dependency id cannot be blank");
            }
            result.add(value);
        }
        return Set.copyOf(result);
    }
    private static String dependencyId(String value) {
        int separator = value.lastIndexOf('@');
        return separator < 1 ? value : value.substring(0, separator);
    }
}
