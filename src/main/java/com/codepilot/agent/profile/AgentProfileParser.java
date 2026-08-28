package com.codepilot.agent.profile;

import com.codepilot.permission.PermissionMode;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict map parser used by future YAML/JSON profile loaders. */
public final class AgentProfileParser {
    private static final Set<String> FIELDS = Set.of(
            "id", "permission_mode", "allowed_tools", "denied_tools",
            "plugins", "provider", "max_iterations");

    private AgentProfileParser() { }

    public static AgentProfile parse(Map<String, ?> values,
                                     Set<String> knownPlugins, Set<String> knownProviders) {
        if (values == null) throw new IllegalArgumentException("profile config is required");
        for (String field : values.keySet()) {
            if (!FIELDS.contains(field)) throw new IllegalArgumentException("Unknown profile field: " + field);
        }
        String id = string(values, "id", true);
        String modeText = string(values, "permission_mode", false);
        PermissionMode mode = modeText.isEmpty() ? PermissionMode.DEFAULT
                : parseMode(modeText);
        Set<String> allow = strings(values.get("allowed_tools"), "allowed_tools");
        Set<String> deny = strings(values.get("denied_tools"), "denied_tools");
        List<String> plugins = List.copyOf(strings(values.get("plugins"), "plugins"));
        String provider = string(values, "provider", false);
        int max = integer(values.get("max_iterations"));
        for (String plugin : plugins) if (knownPlugins != null && !knownPlugins.contains(plugin))
            throw new IllegalArgumentException("Unknown profile plugin: " + plugin);
        if (!provider.isEmpty() && knownProviders != null && !knownProviders.contains(provider))
            throw new IllegalArgumentException("Unknown profile provider: " + provider);
        return new AgentProfile(id, mode, allow, deny, plugins, provider, max);
    }

    private static String string(Map<String, ?> values, String key, boolean required) {
        Object value = values.get(key);
        if (value == null && !required) return "";
        if (!(value instanceof String text) || text.isBlank())
            throw new IllegalArgumentException("profile field must be a non-empty string: " + key);
        return text;
    }

    private static Set<String> strings(Object value, String key) {
        if (value == null) return Set.of();
        if (!(value instanceof List<?> list) || list.stream().anyMatch(item -> !(item instanceof String)))
            throw new IllegalArgumentException("profile field must be a string list: " + key);
        return list.stream().map(String.class::cast)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    private static int integer(Object value) {
        if (value == null) return 0;
        if (!(value instanceof Number number)) throw new IllegalArgumentException("max_iterations must be numeric");
        return number.intValue();
    }

    private static PermissionMode parseMode(String value) {
        for (PermissionMode mode : PermissionMode.values()) {
            if (mode.name().equalsIgnoreCase(value)) return mode;
        }
        throw new IllegalArgumentException("Unknown permission mode: " + value);
    }
}
