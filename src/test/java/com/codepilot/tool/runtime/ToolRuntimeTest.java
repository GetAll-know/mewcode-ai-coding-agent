package com.codepilot.tool.runtime;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import com.codepilot.tool.runtime.adapter.TimeoutAroundInterceptor;
import com.codepilot.tool.runtime.adapter.TraceMetricsAroundInterceptor;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ToolRuntimeTest {
    @Test
    void runsPipelineInFixedOrderAndUsesDeepImmutableArgumentSnapshot() {
        var stages = new ArrayList<String>();
        var registry = new ToolRegistry();
        registry.register(tool("demo", args -> {
            stages.add("body");
            assertThrows(UnsupportedOperationException.class,
                    () -> ((Map<String, Object>) args.get("nested")).put("x", 2));
            assertThrows(UnsupportedOperationException.class,
                    () -> ((List<Object>) args.get("items")).add("x"));
            return ToolResult.success("body");
        }));
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        runtime.addPreInterceptor(execution -> { stages.add("pre"); return PreToolDecision.allow(); });
        runtime.addGuard(execution -> { stages.add("guard"); return Optional.empty(); });
        runtime.addAroundInterceptor((execution, next) -> {
            stages.add("around-before");
            var result = next.proceed(execution);
            stages.add("around-after");
            return result;
        });
        runtime.addPostInterceptor((execution, result) -> { stages.add("post"); return result.withOutput("post"); });
        runtime.addFinalizer((execution, result) -> { stages.add("finalize"); return result.withOutput("final"); });
        runtime.addObserver((execution, result) -> stages.add("observe"));

        var result = runtime.execute("call", "root", "demo",
                Map.of("nested", Map.of("x", 1), "items", List.of("a")), "agent", () -> false);

        assertEquals(ToolExecutionStatus.SUCCESS, result.status());
        assertEquals("final", result.output());
        assertEquals(List.of("pre", "guard", "around-before", "body", "around-after",
                "post", "finalize", "observe"), stages);
    }

    @Test
    void denyAndAskAreFailClosedAndGuardsCannotReallow() {
        var registry = registry(tool("demo", args -> ToolResult.success("unexpected")));
        var denied = new ToolRuntime(registry, registry.globalScope(), null);
        denied.addPreInterceptor(execution -> PreToolDecision.deny("blocked"));
        denied.addPreInterceptor(execution -> PreToolDecision.allow());
        assertEquals(ToolExecutionStatus.DENIED,
                denied.execute("1", null, "demo", Map.of(), "", () -> false).status());

        var ask = new ToolRuntime(registry, registry.globalScope(), null);
        ask.addPreInterceptor(execution -> PreToolDecision.ask("confirm"));
        assertEquals(ToolExecutionStatus.DENIED,
                ask.execute("2", null, "demo", Map.of(), "", () -> false).status());

        var guarded = new ToolRuntime(registry, registry.globalScope(), null);
        guarded.addGuard(execution -> Optional.of("scope denied"));
        assertEquals(ToolExecutionStatus.DENIED,
                guarded.execute("3", null, "demo", Map.of(), "", () -> false).status());
    }

    @Test
    void bodyFailureStillRunsPostAndObserverAndRegistrationUnregistersExactly() throws Exception {
        var registry = registry(tool("demo", args -> { throw new IllegalStateException("boom"); }));
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        AtomicInteger posts = new AtomicInteger();
        AtomicInteger observations = new AtomicInteger();
        var post = runtime.addPostInterceptor((execution, result) -> {
            posts.incrementAndGet();
            assertTrue(result.error());
            return result;
        });
        var observer = runtime.addObserver((execution, result) -> observations.incrementAndGet());

        assertEquals(ToolExecutionStatus.ERROR,
                runtime.execute("1", null, "demo", Map.of(), "", () -> false).status());
        post.close();
        observer.close();
        runtime.execute("2", null, "demo", Map.of(), "", () -> false);
        assertEquals(1, posts.get());
        assertEquals(1, observations.get());
    }

    @Test
    void timeoutCancellationAndUnknownToolEachProduceOneTypedResult() {
        var registry = registry(tool("slow", args -> {
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return ToolResult.success("late");
        }));
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        runtime.addAroundInterceptor(new TimeoutAroundInterceptor(name -> Duration.ofMillis(20)));

        assertEquals(ToolExecutionStatus.TIMEOUT,
                runtime.execute("1", null, "slow", Map.of(), "", () -> false).status());
        assertEquals(ToolExecutionStatus.CANCELLED,
                runtime.execute("2", null, "slow", Map.of(), "", () -> true).status());
        assertEquals(ToolExecutionStatus.UNKNOWN_TOOL,
                runtime.execute("3", null, "missing", Map.of(), "", () -> false).status());
    }

    @Test
    void aroundTraceMetricsClassifyResultAndExposeStableExecutionTrace() {
        var registry = registry(tool("demo", args -> ToolResult.success("ok")));
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        var metrics = new TraceMetricsAroundInterceptor();
        runtime.addAroundInterceptor(metrics);

        var result = runtime.execute("1", null, "demo", Map.of(), "", () -> false);
        var snapshot = metrics.snapshot();

        assertEquals(result.executionId().toString(), snapshot.lastTraceId());
        assertTrue(snapshot.latencyP50Nanos() > 0);
        assertTrue(snapshot.latencyP95Nanos() >= snapshot.latencyP50Nanos());
        assertEquals(1, snapshot.calls());
        assertEquals(1, snapshot.statuses().get(ToolExecutionStatus.SUCCESS));
        assertTrue(result.executionNanos() > 0);
    }

    @Test
    void aroundInterceptorCannotDetachParentCancellationToken() {
        var registry = registry(tool("demo", args -> ToolResult.success("unexpected")));
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        var cancelled = new AtomicBoolean();
        runtime.addAroundInterceptor((execution, next) -> {
            cancelled.set(true);
            var replacement = new ToolExecution(execution.executionId(), execution.callId(),
                    execution.rootCallId(), execution.toolName(), execution.arguments(),
                    execution.agentId(), execution.scope(), () -> false, execution.resolvedTool());
            return next.proceed(replacement);
        });

        var result = runtime.execute("1", null, "demo", Map.of(), "", cancelled::get);

        assertEquals(ToolExecutionStatus.CANCELLED, result.status());
    }

    private static ToolRegistry registry(Tool tool) {
        var registry = new ToolRegistry();
        registry.register(tool);
        return registry;
    }

    private static Tool tool(String name, ToolAction action) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return action.execute(args); }
        };
    }

    @FunctionalInterface
    private interface ToolAction { ToolResult execute(Map<String, Object> args); }
}
