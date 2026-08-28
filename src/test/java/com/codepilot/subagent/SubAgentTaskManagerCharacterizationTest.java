package com.codepilot.subagent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Locks down the existing background sub-agent completion and notification contract. */
class SubAgentTaskManagerCharacterizationTest {
    @TempDir Path project;

    @Test
    void backgroundSubAgentPublishesCompletedTaskAndOneDrainableNotification() throws Exception {
        LlmClient client = (conversation, tools) -> {
            var queue = new LinkedBlockingQueue<StreamEvent>();
            queue.add(new StreamEvent.TextDelta("child-result"));
            queue.add(new StreamEvent.StreamEnd("end_turn", 4, 2));
            return queue;
        };
        SubAgentTaskManager manager = new SubAgentTaskManager();

        String taskId = manager.spawnSubAgent(client, new ToolRegistry(), "openai",
                config(), SubAgentSpec.GENERAL_PURPOSE, "child task");

        SubAgentTaskManager.Task task = waitForTerminal(manager, taskId);
        assertEquals(SubAgentTaskManager.TaskStatus.COMPLETED, task.status());
        assertEquals("child-result", task.output());
        var notifications = manager.drainNotifications();
        assertEquals(1, notifications.size());
        assertEquals(taskId, notifications.getFirst().taskId());
        assertEquals("child-result", notifications.getFirst().output());
        assertFalse(manager.drainNotifications().iterator().hasNext());
    }

    @Test
    void parentCancellationStopsRunningBackgroundChild() throws Exception {
        LlmClient client = (conversation, tools) -> new LinkedBlockingQueue<>();
        SubAgentTaskManager manager = new SubAgentTaskManager();
        AtomicBoolean cancelled = new AtomicBoolean();
        String taskId = manager.spawnSubAgent(client, new ToolRegistry(), "openai",
                config(), SubAgentSpec.GENERAL_PURPOSE, "child task", null, cancelled::get);

        cancelled.set(true);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline
                && manager.getTask(taskId).status() != SubAgentTaskManager.TaskStatus.CANCELLED) {
            Thread.sleep(10);
        }

        assertEquals(SubAgentTaskManager.TaskStatus.CANCELLED, manager.getTask(taskId).status());
    }

    @Test
    void backgroundChildExecutesThroughInheritedPermissionChecker() throws Exception {
        AtomicInteger turns = new AtomicInteger();
        AtomicInteger commandCalls = new AtomicInteger();
        LlmClient client = (conversation, tools) -> {
            var queue = new LinkedBlockingQueue<StreamEvent>();
            if (turns.getAndIncrement() == 0) {
                queue.add(new StreamEvent.ToolCallStart("command", "CommandProbe"));
                queue.add(new StreamEvent.ToolCallComplete("command", "CommandProbe", Map.of()));
                queue.add(new StreamEvent.StreamEnd("tool_use", 2, 1));
            } else {
                queue.add(new StreamEvent.TextDelta("done"));
                queue.add(new StreamEvent.StreamEnd("end_turn", 2, 1));
            }
            return queue;
        };
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.codepilot.tool.Tool() {
            public String name() { return "CommandProbe"; }
            public String description() { return "test"; }
            public com.codepilot.tool.ToolCategory category() {
                return com.codepilot.tool.ToolCategory.COMMAND;
            }
            public Map<String, Object> schema() {
                return Map.of("name", name(), "input_schema", Map.of());
            }
            public com.codepilot.tool.ToolResult execute(Map<String, Object> args) {
                commandCalls.incrementAndGet();
                return com.codepilot.tool.ToolResult.success("unexpected");
            }
        });
        var parent = new com.codepilot.permission.PermissionChecker(
                com.codepilot.permission.PermissionMode.DEFAULT, project);
        var child = new com.codepilot.permission.InheritedPermissionChecker(parent);
        SubAgentTaskManager manager = new SubAgentTaskManager();

        String taskId = manager.spawnSubAgent(client, registry, "openai", config(),
                SubAgentSpec.GENERAL_PURPOSE, "child task", null,
                com.codepilot.tool.runtime.CancellationToken.none(), child);

        assertEquals(SubAgentTaskManager.TaskStatus.COMPLETED,
                waitForTerminal(manager, taskId).status());
        assertEquals(0, commandCalls.get());
    }

    private static SubAgentTaskManager.Task waitForTerminal(
            SubAgentTaskManager manager, String taskId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            SubAgentTaskManager.Task task = manager.getTask(taskId);
            assertNotNull(task);
            if (task.status() == SubAgentTaskManager.TaskStatus.COMPLETED
                    || task.status() == SubAgentTaskManager.TaskStatus.FAILED) {
                return task;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("sub-agent did not finish within five seconds");
    }

    private static ProviderConfig config() {
        ProviderConfig config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test-model");
        config.setContextWindow(128_000);
        config.setMaxOutputTokens(1_024);
        return config;
    }
}
