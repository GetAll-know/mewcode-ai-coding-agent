package com.codepilot.runtime.plugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validated Profile-level configuration for dynamic capability coordination. */
public record DynamicPluginRuntimeConfig(boolean enabled,
                                         Duration quiesceTimeout,
                                         int maxReconciliationActions,
                                         Map<String, List<String>> providerPreferences,
                                         DynamicPluginRetryPolicy retryPolicy) {
    private static final int MIN_RECONCILIATION_ACTIONS = 16;

    public DynamicPluginRuntimeConfig {
        quiesceTimeout = positive(quiesceTimeout, "quiesce timeout");
        if (maxReconciliationActions < MIN_RECONCILIATION_ACTIONS) {
            throw new IllegalArgumentException("max reconciliation actions must be at least "
                    + MIN_RECONCILIATION_ACTIONS);
        }
        providerPreferences = copyPreferences(providerPreferences);
        retryPolicy = java.util.Objects.requireNonNull(retryPolicy, "retry policy");
    }

    /** Defaults used by direct host construction; dynamic operations remain available. */
    public static DynamicPluginRuntimeConfig defaults() {
        return new DynamicPluginRuntimeConfig(true, Duration.ofSeconds(5), 1_024,
                Map.of(), DynamicPluginRetryPolicy.defaults());
    }

    /** Production configuration defaults to static-compatible operation until explicitly enabled. */
    public static DynamicPluginRuntimeConfig fromSettings(Map<String, Object> settings) {
        DynamicPluginRuntimeConfig defaults = defaults();
        if (settings == null) settings = Map.of();
        return new DynamicPluginRuntimeConfig(
                bool(settings, "dynamicEnabled", false),
                duration(settings, "dynamicQuiesceTimeout", defaults.quiesceTimeout()),
                integer(settings, "dynamicMaxReconciliationActions",
                        defaults.maxReconciliationActions()),
                preferences(settings.get("providerPreferences")),
                DynamicPluginRetryPolicy.fromSettings(settings));
    }

    public List<String> preferencesFor(CapabilityKey key) {
        return providerPreferences.getOrDefault(key.displayName(), List.of());
    }

    private static Map<String, List<String>> preferences(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> values)) {
            throw new IllegalArgumentException("invalid plugins field: providerPreferences");
        }
        LinkedHashMap<String, List<String>> result = new LinkedHashMap<>();
        values.forEach((rawKey, rawValue) -> {
            String key = String.valueOf(rawKey).trim();
            if (key.isBlank() || result.containsKey(key)) {
                throw new IllegalArgumentException("invalid provider preference capability: " + key);
            }
            if (!(rawValue instanceof java.util.Collection<?> items) || items.isEmpty()) {
                throw new IllegalArgumentException("provider preference must be a non-empty list: " + key);
            }
            ArrayList<String> plugins = new ArrayList<>();
            for (Object item : items) {
                if (!(item instanceof String pluginId) || pluginId.isBlank()
                        || !pluginId.matches("[A-Za-z0-9._-]+") || plugins.contains(pluginId)) {
                    throw new IllegalArgumentException("invalid preferred plugin id for " + key);
                }
                plugins.add(pluginId);
            }
            result.put(key, List.copyOf(plugins));
        });
        return Map.copyOf(result);
    }

    private static Map<String, List<String>> copyPreferences(Map<String, List<String>> values) {
        if (values == null || values.isEmpty()) return Map.of();
        LinkedHashMap<String, List<String>> result = new LinkedHashMap<>();
        values.forEach((key, plugins) -> {
            if (key == null || key.isBlank() || plugins == null || plugins.isEmpty()) {
                throw new IllegalArgumentException("invalid provider preferences");
            }
            result.put(key, List.copyOf(plugins));
        });
        return Map.copyOf(result);
    }

    private static boolean bool(Map<String, Object> settings, String key, boolean fallback) {
        Object value = settings.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean bool) return bool;
        throw new IllegalArgumentException("invalid plugins field: " + key);
    }

    private static int integer(Map<String, Object> settings, String key, int fallback) {
        Object value = settings.get(key);
        if (value == null) return fallback;
        if (value instanceof Number number && number.doubleValue() == number.intValue()) {
            return number.intValue();
        }
        throw new IllegalArgumentException("invalid plugins field: " + key);
    }

    private static Duration duration(Map<String, Object> settings, String key, Duration fallback) {
        Object value = settings.get(key);
        if (value == null) return fallback;
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("invalid plugins field: " + key);
        }
        try {
            return Duration.parse(text);
        } catch (Exception failure) {
            throw new IllegalArgumentException("invalid plugins field: " + key, failure);
        }
    }

    private static Duration positive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        try { value.toNanos(); }
        catch (ArithmeticException failure) {
            throw new IllegalArgumentException(name + " is too large", failure);
        }
        return value;
    }
}
