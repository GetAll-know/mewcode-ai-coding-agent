package com.codepilot.memory.v2.maintenance;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Bounded in-process telemetry containing no request or memory content. */
public final class MemoryOperationalMetrics {
    private final int windowSize;
    private final ArrayDeque<RecallObservation> recalls = new ArrayDeque<>();

    public MemoryOperationalMetrics(int windowSize) {
        if (windowSize <= 0) throw new IllegalArgumentException("windowSize must be positive");
        this.windowSize = windowSize;
    }

    public synchronized void recordRecall(long durationMillis, DegradationCode degradationCode,
                                          boolean budgetTruncated, Instant time) {
        if (durationMillis < 0) throw new IllegalArgumentException("durationMillis must be non-negative");
        RecallObservation value = new RecallObservation(durationMillis,
                degradationCode == null ? DegradationCode.NONE : degradationCode,
                budgetTruncated, time == null ? Instant.now() : time);
        recalls.addLast(value);
        while (recalls.size() > windowSize) recalls.removeFirst();
    }

    public synchronized Snapshot snapshot() {
        if (recalls.isEmpty()) return new Snapshot(0, 0, 0, 0, 0, Map.of());
        long degraded = recalls.stream().filter(value -> value.degradationCode() != DegradationCode.NONE).count();
        long truncated = recalls.stream().filter(RecallObservation::budgetTruncated).count();
        ArrayList<Long> durations = new ArrayList<>(); recalls.forEach(value -> durations.add(value.durationMillis()));
        durations.sort(Comparator.naturalOrder());
        int index = Math.max(0, (int) Math.ceil(durations.size() * 0.95) - 1);
        EnumMap<DegradationCode, Long> codes = new EnumMap<>(DegradationCode.class);
        for (RecallObservation value : recalls) {
            if (value.degradationCode() != DegradationCode.NONE) codes.merge(value.degradationCode(), 1L, Long::sum);
        }
        return new Snapshot(recalls.size(), degraded, (double) degraded / recalls.size(),
                truncated, durations.get(index), Map.copyOf(codes));
    }

    public enum DegradationCode { NONE, DEADLINE, INDEX_UNAVAILABLE, STORE_UNAVAILABLE, BUDGET }
    private record RecallObservation(long durationMillis, DegradationCode degradationCode,
                                     boolean budgetTruncated, Instant time) { }
    public record Snapshot(long recallCount, long degradedCount, double degradationRate,
                           long budgetTruncations, long p95DurationMillis,
                           Map<DegradationCode, Long> degradationCodes) {
        public Snapshot { degradationCodes = degradationCodes == null ? Map.of() : Map.copyOf(degradationCodes); }
    }
}
