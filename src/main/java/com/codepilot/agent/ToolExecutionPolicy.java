package com.codepilot.agent;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Runtime limits for local tool execution. */
public final class ToolExecutionPolicy {
    public static final int DEFAULT_MAX_READ_CONCURRENCY = 8;
    public static final Duration DEFAULT_TOOL_TIMEOUT = Duration.ofSeconds(120);

    private final int maxReadConcurrency;
    private final Duration defaultTimeout;
    private final Map<String, Duration> toolTimeouts;

    public ToolExecutionPolicy(int maxReadConcurrency, Duration defaultTimeout,
                               Map<String, Duration> toolTimeouts) {
        if (maxReadConcurrency < 1) {
            throw new IllegalArgumentException("maxReadConcurrency must be >= 1");
        }
        if (defaultTimeout == null || defaultTimeout.isZero() || defaultTimeout.isNegative()) {
            throw new IllegalArgumentException("defaultTimeout must be positive");
        }
        this.maxReadConcurrency = maxReadConcurrency;
        this.defaultTimeout = defaultTimeout;
        var validated = new LinkedHashMap<String, Duration>();
        if (toolTimeouts != null) {
            for (var entry : toolTimeouts.entrySet()) {
                Duration timeout = entry.getValue();
                if (entry.getKey() == null || entry.getKey().isBlank()
                        || timeout == null || timeout.isZero() || timeout.isNegative()) {
                    throw new IllegalArgumentException("Tool timeout entries must have a name and positive duration");
                }
                validated.put(entry.getKey(), timeout);
            }
        }
        this.toolTimeouts = Map.copyOf(validated);
    }

    public static ToolExecutionPolicy defaults() {
        return new ToolExecutionPolicy(
                DEFAULT_MAX_READ_CONCURRENCY, DEFAULT_TOOL_TIMEOUT, Map.of());
    }

    public int maxReadConcurrency() { return maxReadConcurrency; }
    public Duration defaultTimeout() { return defaultTimeout; }
    public Map<String, Duration> toolTimeouts() { return toolTimeouts; }

    public Duration timeoutFor(String toolName) {
        return toolTimeouts.getOrDefault(toolName, defaultTimeout);
    }
}
