package com.codepilot.agent;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaskConvergenceGuardTest {

    @Test
    void warnsOnThirdIdenticalBatchAndStopsOnFourth() {
        var guard = new TaskConvergenceGuard();
        var calls = List.of(call("ReadFile", Map.of("file_path", "README.md")));

        assertEquals(TaskConvergenceGuard.Action.EXECUTE, execute(guard, calls, "same").action());
        assertEquals(TaskConvergenceGuard.Action.EXECUTE, execute(guard, calls, "same").action());
        assertEquals(TaskConvergenceGuard.Action.WARN, guard.beforeExecute(calls).action());
        assertEquals(TaskConvergenceGuard.Action.STOP, guard.beforeExecute(calls).action());
    }

    @Test
    void changedArgumentsResetTheConsecutiveCounter() {
        var guard = new TaskConvergenceGuard();
        var first = List.of(call("ReadFile", Map.of("file_path", "a.txt")));
        var changed = List.of(call("ReadFile", Map.of("file_path", "b.txt")));

        execute(guard, first, "same");
        execute(guard, first, "same");
        var decision = guard.beforeExecute(changed);

        assertEquals(TaskConvergenceGuard.Action.EXECUTE, decision.action());
        assertEquals(1, decision.consecutiveIdenticalBatches());
    }

    @Test
    void mapKeyOrderDoesNotBypassDetection() {
        var guard = new TaskConvergenceGuard();
        var leftArgs = new LinkedHashMap<String, Object>();
        leftArgs.put("path", "src");
        leftArgs.put("options", Map.of("depth", 2, "hidden", true));
        var rightArgs = new LinkedHashMap<String, Object>();
        rightArgs.put("options", Map.of("hidden", true, "depth", 2));
        rightArgs.put("path", "src");

        execute(guard, List.of(call("Glob", leftArgs)), "same");
        execute(guard, List.of(call("Glob", rightArgs)), "same");
        var decision = guard.beforeExecute(List.of(call("Glob", leftArgs)));

        assertEquals(TaskConvergenceGuard.Action.WARN, decision.action());
    }

    @Test
    void aDifferentBatchShapeResetsDetection() {
        var guard = new TaskConvergenceGuard();
        var oneCall = List.of(call("ReadFile", Map.of("file_path", "a.txt")));
        var twoCalls = List.of(
                call("ReadFile", Map.of("file_path", "a.txt")),
                call("ReadFile", Map.of("file_path", "b.txt"))
        );

        execute(guard, oneCall, "same");
        execute(guard, oneCall, "same");
        var decision = guard.beforeExecute(twoCalls);

        assertEquals(TaskConvergenceGuard.Action.EXECUTE, decision.action());
        assertEquals(1, decision.consecutiveIdenticalBatches());
    }

    @Test
    void changingToolOutputCountsAsProgress() {
        var guard = new TaskConvergenceGuard();
        var calls = List.of(call("TaskGet", Map.of("taskId", "42")));

        execute(guard, calls, "running");
        execute(guard, calls, "completed");
        var decision = guard.beforeExecute(calls);

        assertEquals(TaskConvergenceGuard.Action.EXECUTE, decision.action());
        assertEquals(2, decision.consecutiveIdenticalBatches());
    }

    private static TaskConvergenceGuard.Decision execute(
            TaskConvergenceGuard guard,
            List<StreamingExecutor.ToolCallInfo> calls,
            String output) {
        var decision = guard.beforeExecute(calls);
        if (decision.action() == TaskConvergenceGuard.Action.EXECUTE) {
            guard.recordOutcome(calls, List.of(new StreamingExecutor.ToolExecResult(
                    "ignored-id", output, false)));
        }
        return decision;
    }

    private static StreamingExecutor.ToolCallInfo call(String name, Map<String, Object> args) {
        return new StreamingExecutor.ToolCallInfo("ignored-id", name, args);
    }
}
