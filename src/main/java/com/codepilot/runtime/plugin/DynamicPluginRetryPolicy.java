package com.codepilot.runtime.plugin;

import java.time.Duration;
import java.util.Map;

/** Bounded automatic retry policy for explicitly retryable activation failures. */
public record DynamicPluginRetryPolicy(int maxRetries,
                                       Duration initialBackoff,
                                       Duration maxBackoff,
                                       Duration totalTimeout) {
    public DynamicPluginRetryPolicy {
        if (maxRetries < 0) throw new IllegalArgumentException("max retries must be non-negative");
        initialBackoff = positive(initialBackoff, "initial backoff");
        maxBackoff = positive(maxBackoff, "max backoff");
        totalTimeout = positive(totalTimeout, "total timeout");
        if (maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException("max backoff must not be shorter than initial backoff");
        }
    }

    public static DynamicPluginRetryPolicy defaults() {
        return new DynamicPluginRetryPolicy(3, Duration.ofMillis(250),
                Duration.ofSeconds(5), Duration.ofSeconds(30));
    }

    public static DynamicPluginRetryPolicy fromSettings(Map<String, Object> settings) {
        DynamicPluginRetryPolicy defaults = defaults();
        if (settings == null || settings.isEmpty()) return defaults;
        return new DynamicPluginRetryPolicy(
                integer(settings, "dynamicRetryMaxRetries", defaults.maxRetries()),
                duration(settings, "dynamicRetryInitialBackoff", defaults.initialBackoff()),
                duration(settings, "dynamicRetryMaxBackoff", defaults.maxBackoff()),
                duration(settings, "dynamicRetryTotalTimeout", defaults.totalTimeout()));
    }

    Duration delayForAttempt(int attempt) {
        if (attempt <= 0) throw new IllegalArgumentException("retry attempt must be positive");
        long initial = initialBackoff.toNanos();
        int shift = Math.min(30, attempt - 1);
        long scaled = initial > (Long.MAX_VALUE >> shift) ? Long.MAX_VALUE : initial << shift;
        return Duration.ofNanos(Math.min(maxBackoff.toNanos(), scaled));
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
        try {
            value.toNanos();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException(name + " is too large", failure);
        }
        return value;
    }
}
