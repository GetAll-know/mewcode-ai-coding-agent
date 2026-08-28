package com.codepilot.memory.v2.retrieval;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** Uses the active model's exact counter and safely falls back when that provider is unavailable. */
public final class ProviderTokenEstimator implements TokenEstimator {
    public static final String VERSION = "provider-token-estimator-v1";
    private static final Duration DEFAULT_DEADLINE = Duration.ofMillis(50);

    private final ExactTokenCounter exactCounter;
    private final TokenEstimator fallback;
    private final Duration deadline;
    private final AtomicLong fallbackCount = new AtomicLong();

    public ProviderTokenEstimator(ExactTokenCounter exactCounter) {
        this(exactCounter, new ConservativeTokenEstimator(), DEFAULT_DEADLINE);
    }

    public ProviderTokenEstimator(ExactTokenCounter exactCounter, TokenEstimator fallback) {
        this(exactCounter, fallback, DEFAULT_DEADLINE);
    }

    public ProviderTokenEstimator(ExactTokenCounter exactCounter, TokenEstimator fallback,
                                  Duration deadline) {
        this.exactCounter = java.util.Objects.requireNonNull(exactCounter, "exactCounter");
        this.fallback = java.util.Objects.requireNonNull(fallback, "fallback");
        if (deadline == null || deadline.isZero() || deadline.isNegative()) {
            throw new IllegalArgumentException("deadline must be positive");
        }
        this.deadline = deadline;
    }

    @Override
    public int estimate(String text) {
        var executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                .name("memory-token-count-", 0).factory());
        try {
            var future = executor.submit(() -> exactCounter.count(text == null ? "" : text));
            int count = future.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
            if (count < 0) throw new IllegalStateException("exact token counter returned a negative value");
            return count;
        } catch (TimeoutException | ExecutionException | RuntimeException unavailable) {
            fallbackCount.incrementAndGet();
            return fallback.estimate(text);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fallbackCount.incrementAndGet();
            return fallback.estimate(text);
        } finally {
            executor.shutdownNow();
        }
    }

    public long fallbackCount() {
        return fallbackCount.get();
    }

    @Override
    public String version() {
        String exactVersion;
        try {
            exactVersion = exactCounter.version();
        } catch (RuntimeException unavailable) {
            exactVersion = "unavailable";
        }
        String fallbackVersion;
        try {
            fallbackVersion = fallback.version();
        } catch (RuntimeException unavailable) {
            fallbackVersion = "unavailable";
        }
        return VERSION + "[exact=" + safe(exactVersion)
                + ",fallback=" + safe(fallbackVersion) + "]";
    }

    private String safe(String value) {
        if (value == null || value.isBlank()) return "unspecified";
        return value.replaceAll("[^A-Za-z0-9._@/-]", "_");
    }
}
