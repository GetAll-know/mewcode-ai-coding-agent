package com.codepilot.tool.runtime.adapter;

import com.codepilot.tool.runtime.AroundToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolExecutionStatus;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/** Per-call trace identity and status/latency metrics at the pipeline boundary. */
public final class TraceMetricsAroundInterceptor implements AroundToolInterceptor {
    private final LongAdder calls = new LongAdder();
    private final LongAdder totalNanos = new LongAdder();
    private final Map<ToolExecutionStatus, LongAdder> statuses = new ConcurrentHashMap<>();
    private final AtomicReference<String> lastTraceId = new AtomicReference<>("");
    private final long[] recentLatencies = new long[2048];
    private int latencyCount;
    private int latencyCursor;

    @Override
    public ToolExecutionResult intercept(ToolExecution execution, Chain next) throws Exception {
        long started = System.nanoTime();
        lastTraceId.set(execution.executionId().toString());
        calls.increment();
        ToolExecutionResult result = next.proceed(execution);
        long elapsed = System.nanoTime() - started;
        totalNanos.add(elapsed);
        recordLatency(elapsed);
        statuses.computeIfAbsent(result.status(), ignored -> new LongAdder()).increment();
        return result.withExecutionNanos(elapsed);
    }

    public Snapshot snapshot() {
        var counts = new EnumMap<ToolExecutionStatus, Long>(ToolExecutionStatus.class);
        statuses.forEach((status, count) -> counts.put(status, count.sum()));
        long[] sample;
        synchronized (recentLatencies) {
            sample = java.util.Arrays.copyOf(recentLatencies, Math.min(latencyCount, recentLatencies.length));
        }
        java.util.Arrays.sort(sample);
        return new Snapshot(lastTraceId.get(), calls.sum(), totalNanos.sum(), Map.copyOf(counts),
                percentile(sample, 50), percentile(sample, 95));
    }

    private void recordLatency(long value) {
        synchronized (recentLatencies) {
            recentLatencies[latencyCursor] = value;
            latencyCursor = (latencyCursor + 1) % recentLatencies.length;
            latencyCount++;
        }
    }
    private static long percentile(long[] sorted, int p) {
        if (sorted.length == 0) return 0;
        return sorted[Math.max(0, (int) Math.ceil(sorted.length * p / 100.0) - 1)];
    }

    public record Snapshot(String lastTraceId, long calls, long totalNanos,
                           Map<ToolExecutionStatus, Long> statuses,
                           long latencyP50Nanos, long latencyP95Nanos) { }
}
