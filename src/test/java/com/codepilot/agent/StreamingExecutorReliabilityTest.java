package com.codepilot.agent;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import com.codepilot.tool.runtime.ToolRuntime;
import com.codepilot.tool.runtime.adapter.TimeoutAroundInterceptor;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StreamingExecutorReliabilityTest {

    @Test
    void boundsReadConcurrencyAndPreservesInputOrder() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger observedPeak = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Read", ToolCategory.READ, args -> {
            int now = active.incrementAndGet();
            observedPeak.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(25);
                return ToolResult.success("ok-" + args.get("index"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ToolResult.error("cancelled");
            } finally {
                active.decrementAndGet();
            }
        }));

        var executor = executor(registry,
                new ToolExecutionPolicy(4, Duration.ofSeconds(2), Map.of()),
                new ExecutionCancellation());
        List<StreamingExecutor.ToolCallInfo> calls = new ArrayList<>();
        for (int index = 0; index < 20; index++) {
            calls.add(new StreamingExecutor.ToolCallInfo("id-" + index, "Read", Map.of("index", index)));
        }

        var batch = executor.executeBatch(calls);

        assertEquals(20, batch.results().size());
        assertEquals(20, batch.metrics().succeeded());
        assertEquals(4, observedPeak.get());
        assertEquals(4, batch.metrics().peakConcurrency());
        for (int index = 0; index < calls.size(); index++) {
            assertEquals("id-" + index, batch.results().get(index).toolId());
            assertEquals("ok-" + index, batch.results().get(index).output());
        }
    }

    @Test
    void isolatesFailuresTimesOutSlowToolsAndReturnsOneResultPerCall() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Fast", ToolCategory.READ,
                args -> ToolResult.success("fast")));
        registry.register(tool("Fail", ToolCategory.READ,
                args -> { throw new IllegalStateException("boom"); }));
        registry.register(tool("Slow", ToolCategory.READ, args -> {
            try {
                Thread.sleep(500);
                return ToolResult.success("late");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ToolResult.error("interrupted");
            }
        }));
        var policy = new ToolExecutionPolicy(3, Duration.ofSeconds(1),
                Map.of("Slow", Duration.ofMillis(40)));
        var executor = executor(registry, policy, new ExecutionCancellation());
        var calls = List.of(
                call("1", "Fast"), call("2", "Slow"), call("3", "Fail"),
                call("4", "Missing"), call("5", "Fast"));

        var batch = executor.executeBatch(calls);

        assertEquals(calls.size(), batch.results().size());
        assertEquals(List.of("1", "2", "3", "4", "5"),
                batch.results().stream().map(StreamingExecutor.ToolExecResult::toolId).toList());
        assertEquals(2, batch.metrics().succeeded());
        assertEquals(2, batch.metrics().failed());
        assertEquals(1, batch.metrics().timedOut());
        assertEquals(StreamingExecutor.ExecutionStatus.TIMEOUT, batch.results().get(1).status());
        assertTrue(batch.results().stream().allMatch(result -> !result.traceId().isBlank()));
    }

    @Test
    void cancelledBatchStillReturnsExplicitResults() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Read", ToolCategory.READ, args -> ToolResult.success("unexpected")));
        ExecutionCancellation cancellation = new ExecutionCancellation();
        cancellation.cancel();
        var executor = executor(registry, ToolExecutionPolicy.defaults(), cancellation);

        var batch = executor.executeBatch(List.of(call("1", "Read"), call("2", "Read")));

        assertEquals(2, batch.results().size());
        assertEquals(2, batch.metrics().cancelled());
        assertTrue(batch.results().stream()
                .allMatch(result -> result.status() == StreamingExecutor.ExecutionStatus.CANCELLED));
    }

    @Test
    void timeoutDoesNotWaitForNonCooperativeToolShutdown() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Busy", ToolCategory.READ, args -> {
            long end = System.nanoTime() + Duration.ofMillis(400).toNanos();
            while (System.nanoTime() < end) {
                // Deliberately ignores interruption to verify executor shutdown is non-blocking.
            }
            return ToolResult.success("late");
        }));
        var policy = new ToolExecutionPolicy(1, Duration.ofMillis(35), Map.of());
        var executor = executor(registry, policy, new ExecutionCancellation());

        long started = System.nanoTime();
        var batch = executor.executeBatch(List.of(call("1", "Busy")));
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertEquals(1, batch.metrics().timedOut());
        assertTrue(elapsedMillis < 250, "timeout waited for non-cooperative tool: " + elapsedMillis + " ms");
    }

    private static StreamingExecutor executor(ToolRegistry registry, ToolExecutionPolicy policy,
                                                ExecutionCancellation cancellation) {
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        runtime.addAroundInterceptor(new TimeoutAroundInterceptor(policy::timeoutFor));
        return new StreamingExecutor(runtime, new LinkedBlockingQueue<>(), policy, cancellation);
    }

    private static StreamingExecutor.ToolCallInfo call(String id, String name) {
        return new StreamingExecutor.ToolCallInfo(id, name, Map.of());
    }

    private static Tool tool(String name, ToolCategory category, ToolAction action) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return category; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return action.execute(args); }
        };
    }

    @FunctionalInterface
    private interface ToolAction {
        ToolResult execute(Map<String, Object> args);
    }
}
