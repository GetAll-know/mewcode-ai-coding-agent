package com.codepilot.agent;

import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolExecutionStatus;
import com.codepilot.tool.runtime.ToolRuntime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Batch scheduler for model tool calls. It owns only concurrency and ordered
 * live delivery; every actual execution is delegated to {@link ToolRuntime}.
 */
public final class StreamingExecutor {
    private final ToolRuntime runtime;
    private final BlockingQueue<AgentEvent> eventQueue;
    private final ToolExecutionPolicy policy;
    private final ExecutionCancellation cancellation;
    private final String agentId;

    public record ToolCallInfo(String toolId, String toolName, Map<String, Object> args) {}
    public enum ExecutionStatus { SUCCESS, ERROR, TIMEOUT, CANCELLED }

    public record ToolExecResult(
            String toolId, String output, boolean isError, ExecutionStatus status,
            String traceId, long queueWaitNanos, long executionNanos) {
        public ToolExecResult(String toolId, String output, boolean isError) {
            this(toolId, output, isError,
                    isError ? ExecutionStatus.ERROR : ExecutionStatus.SUCCESS,
                    "", 0, 0);
        }
    }

    public record ExecutionMetrics(
            String traceId, int totalCalls, int succeeded, int failed,
            int timedOut, int cancelled, int peakConcurrency,
            double queueWaitP50Ms, double executionP50Ms,
            double executionP95Ms, double wallTimeMs) {}

    public record BatchExecutionResult(List<ToolExecResult> results, ExecutionMetrics metrics) {}
    private record IndexedCall(int index, ToolCallInfo call) {}
    private record PendingCall(IndexedCall indexed, Future<ToolExecResult> future, String traceId) {}

    public StreamingExecutor(ToolRuntime runtime, BlockingQueue<AgentEvent> eventQueue,
                             ToolExecutionPolicy policy, ExecutionCancellation cancellation) {
        this(runtime, eventQueue, policy, cancellation, "");
    }

    public StreamingExecutor(ToolRuntime runtime, BlockingQueue<AgentEvent> eventQueue,
                             ToolExecutionPolicy policy, ExecutionCancellation cancellation,
                             String agentId) {
        if (runtime == null) throw new IllegalArgumentException("tool runtime is required");
        this.runtime = runtime;
        this.eventQueue = eventQueue;
        this.policy = policy == null ? ToolExecutionPolicy.defaults() : policy;
        this.cancellation = cancellation == null ? new ExecutionCancellation() : cancellation;
        this.agentId = agentId == null ? "" : agentId;
    }

    public List<ToolExecResult> executeAll(List<ToolCallInfo> calls) {
        return executeBatch(calls).results();
    }

    public BatchExecutionResult executeBatch(List<ToolCallInfo> calls) {
        List<ToolCallInfo> safeCalls = calls == null ? List.of() : List.copyOf(calls);
        String batchTraceId = UUID.randomUUID().toString();
        long batchStarted = System.nanoTime();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        ToolExecResult[] ordered = new ToolExecResult[safeCalls.size()];
        var readCalls = new ArrayList<IndexedCall>();
        var otherCalls = new ArrayList<IndexedCall>();

        for (int index = 0; index < safeCalls.size(); index++) {
            var indexed = new IndexedCall(index, safeCalls.get(index));
            if (runtime.categoryOf(indexed.call().toolName()) == ToolCategory.READ) readCalls.add(indexed);
            else otherCalls.add(indexed);
        }

        executeReadCalls(readCalls, ordered, batchTraceId, active, peak);
        executeSequentialCalls(otherCalls, ordered, batchTraceId, active, peak);

        for (int index = 0; index < ordered.length; index++) {
            if (ordered[index] == null) ordered[index] = invoke(safeCalls.get(index), batchTraceId + ":" + index, 0);
            emitResult(safeCalls.get(index), ordered[index]);
        }

        List<ToolExecResult> results = List.copyOf(Arrays.asList(ordered));
        return new BatchExecutionResult(results, metrics(
                batchTraceId, results, peak.get(), System.nanoTime() - batchStarted));
    }

    private void executeReadCalls(List<IndexedCall> calls, ToolExecResult[] ordered,
                                  String batchTraceId, AtomicInteger active, AtomicInteger peak) {
        if (calls.isEmpty()) return;
        Semaphore permits = new Semaphore(policy.maxReadConcurrency());
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = new ArrayList<PendingCall>();
            for (IndexedCall indexed : calls) {
                String traceId = batchTraceId + ":" + indexed.index();
                Future<ToolExecResult> future = executor.submit(() -> {
                    long queued = System.nanoTime();
                    boolean acquired = false;
                    try {
                        permits.acquire();
                        acquired = true;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        cancellation.cancel();
                    }
                    long wait = System.nanoTime() - queued;
                    int now = active.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    try {
                        return invoke(indexed.call(), traceId, wait);
                    } finally {
                        active.decrementAndGet();
                        if (acquired) permits.release();
                    }
                });
                pending.add(new PendingCall(indexed, future, traceId));
            }
            for (PendingCall item : pending) ordered[item.indexed().index()] = await(item);
        }
    }

    private void executeSequentialCalls(List<IndexedCall> calls, ToolExecResult[] ordered,
                                        String batchTraceId, AtomicInteger active, AtomicInteger peak) {
        for (IndexedCall indexed : calls) {
            int now = active.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            try {
                ordered[indexed.index()] = invoke(indexed.call(), batchTraceId + ":" + indexed.index(), 0);
            } finally {
                active.decrementAndGet();
            }
        }
    }

    private ToolExecResult await(PendingCall pending) {
        try {
            return pending.future().get();
        } catch (InterruptedException e) {
            cancellation.cancel();
            Thread.currentThread().interrupt();
        } catch (ExecutionException ignored) {
            // Re-enter ToolRuntime to preserve one result per model call.
        }
        return invoke(pending.indexed().call(), pending.traceId(), 0);
    }

    private ToolExecResult invoke(ToolCallInfo call, String traceId, long queueWaitNanos) {
        ToolExecutionResult result = runtime.execute(call.toolId(), call.toolId(),
                call.toolName(), call.args(), agentId, cancellation);
        return new ToolExecResult(call.toolId(), result.output(), result.error(),
                mapStatus(result.status()), traceId, queueWaitNanos, result.executionNanos());
    }

    private static ExecutionStatus mapStatus(ToolExecutionStatus status) {
        return switch (status) {
            case SUCCESS -> ExecutionStatus.SUCCESS;
            case TIMEOUT -> ExecutionStatus.TIMEOUT;
            case CANCELLED -> ExecutionStatus.CANCELLED;
            case ERROR, DENIED, UNKNOWN_TOOL -> ExecutionStatus.ERROR;
        };
    }

    private void emitResult(ToolCallInfo call, ToolExecResult result) {
        if (eventQueue == null) return;
        try {
            eventQueue.put(new AgentEvent.ToolResultEvent(call.toolId(), call.toolName(),
                    result.output(), result.isError(), result.executionNanos() / 1_000_000_000.0));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ExecutionMetrics metrics(String traceId, List<ToolExecResult> results,
                                            int peakConcurrency, long wallNanos) {
        int succeeded = 0, failed = 0, timedOut = 0, cancelled = 0;
        long[] waits = new long[results.size()];
        long[] executions = new long[results.size()];
        for (int index = 0; index < results.size(); index++) {
            ToolExecResult result = results.get(index);
            waits[index] = result.queueWaitNanos();
            executions[index] = result.executionNanos();
            switch (result.status()) {
                case SUCCESS -> succeeded++;
                case ERROR -> failed++;
                case TIMEOUT -> timedOut++;
                case CANCELLED -> cancelled++;
            }
        }
        return new ExecutionMetrics(traceId, results.size(), succeeded, failed,
                timedOut, cancelled, peakConcurrency, nanosToMillis(percentile(waits, 50)),
                nanosToMillis(percentile(executions, 50)),
                nanosToMillis(percentile(executions, 95)), nanosToMillis(wallNanos));
    }

    private static long percentile(long[] values, int percentile) {
        if (values.length == 0) return 0;
        long[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int index = (int) Math.ceil(percentile / 100.0 * copy.length) - 1;
        return copy[Math.max(0, Math.min(index, copy.length - 1))];
    }

    private static double nanosToMillis(long nanos) {
        return Math.round(nanos / 10_000.0) / 100.0;
    }
}
