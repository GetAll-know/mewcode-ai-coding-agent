// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.subagent;

import com.codepilot.agent.AgentEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory task manager for tracking background sub-agent tasks.
 * Accumulates notifications that the parent agent can drain between turns.
 */
public class SubAgentTaskManager {

    public enum TaskStatus { PENDING, RUNNING, COMPLETED, FAILED, CANCELLED }

    public record Task(String id, String name, TaskStatus status, String output, String error) {}

    public record TaskNotification(String taskId, String name, TaskStatus status, String output) {}

    private final Map<String, TaskEntry> tasks = new LinkedHashMap<>();

    private final List<TaskNotification> notifications = new ArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger();

    private static class TaskEntry {
        final String id;
        final String name;
        volatile TaskStatus status;
        volatile String output;
        volatile String error;
        volatile Thread thread;
        volatile com.codepilot.agent.Agent agent;

        TaskEntry(String id, String name) {
            this.id = id;
            this.name = name;
            this.status = TaskStatus.PENDING;
        }
    }

    public synchronized String createTask(String name) {
        String id = "task_" + nextId.incrementAndGet();
        tasks.put(id, new TaskEntry(id, name));
        return id;
    }

    public synchronized void setRunning(String id, Thread thread) {
        TaskEntry t = tasks.get(id);
        if (t != null) {
            t.status = TaskStatus.RUNNING;
            t.thread = thread;
        }
    }

    public synchronized void setCompleted(String id, String output) {
        TaskEntry t = tasks.get(id);
        if (t != null && t.status != TaskStatus.CANCELLED) {
            t.status = TaskStatus.COMPLETED;
            t.output = output;
            notifications.add(new TaskNotification(id, t.name, TaskStatus.COMPLETED, output));
        }
    }

    public synchronized void setFailed(String id, String errMsg) {
        TaskEntry t = tasks.get(id);
        if (t != null && t.status != TaskStatus.CANCELLED) {
            t.status = TaskStatus.FAILED;
            t.error = errMsg;
            notifications.add(new TaskNotification(id, t.name, TaskStatus.FAILED, errMsg));
        }
    }

    public synchronized void cancelTask(String id) {
        TaskEntry t = tasks.get(id);
        if (t != null && t.status == TaskStatus.RUNNING) {
            t.status = TaskStatus.CANCELLED;
            if (t.agent != null) {
                t.agent.cancel();
            }
            if (t.thread != null) {
                t.thread.interrupt();
            }
            notifications.add(new TaskNotification(id, t.name, TaskStatus.CANCELLED, ""));
        }
    }

    private synchronized void attachAgent(String id, com.codepilot.agent.Agent agent) {
        TaskEntry task = tasks.get(id);
        if (task == null) return;
        task.agent = agent;
        if (task.status == TaskStatus.CANCELLED) {
            agent.cancel();
        }
    }

    public synchronized List<TaskNotification> drainNotifications() {
        var result = new ArrayList<>(notifications);
        notifications.clear();
        return result;
    }

    public synchronized Task getTask(String id) {
        TaskEntry t = tasks.get(id);
        if (t == null) return null;
        return new Task(t.id, t.name, t.status, t.output, t.error);
    }

    public synchronized List<Task> listTasks() {
        return tasks.values().stream()
                .map(t -> new Task(t.id, t.name, t.status, t.output, t.error))
                .toList();
    }

    public synchronized void closeAll() {
        for (TaskEntry task : tasks.values()) {
            if (task.status != TaskStatus.RUNNING && task.status != TaskStatus.PENDING) continue;
            task.status = TaskStatus.CANCELLED;
            if (task.agent != null) task.agent.cancel();
            if (task.thread != null) task.thread.interrupt();
        }
    }

    /**
     * Spawn a sub-agent in a background virtual thread, tracked by this manager.
     */
    public String spawnSubAgent(
            com.codepilot.llm.LlmClient client,
            com.codepilot.tool.ToolRegistry registry,
            String protocol,
            com.codepilot.config.ProviderConfig cfg,
            SubAgentSpec spec,
            String prompt
    ) {
        return spawnSubAgent(client, registry, protocol, cfg, spec, prompt, null,
                com.codepilot.tool.runtime.CancellationToken.none());
    }

    /**
     * Spawn variant that lets the caller pre-seed the child agent's
     * tool-result decision log with a clone of the parent's state. Used by
     * the fork path so parent and child share a byte-identical prompt-cache
     * prefix on tool_use_ids that exist in their shared history.
     */
    public String spawnSubAgent(
            com.codepilot.llm.LlmClient client,
            com.codepilot.tool.ToolRegistry registry,
            String protocol,
            com.codepilot.config.ProviderConfig cfg,
            SubAgentSpec spec,
            String prompt,
            com.codepilot.toolresult.ContentReplacementState parentState
    ) {
        return spawnSubAgent(client, registry, protocol, cfg, spec, prompt, parentState,
                com.codepilot.tool.runtime.CancellationToken.none());
    }

    public String spawnSubAgent(
            com.codepilot.llm.LlmClient client,
            com.codepilot.tool.ToolRegistry registry,
            String protocol,
            com.codepilot.config.ProviderConfig cfg,
            SubAgentSpec spec,
            String prompt,
            com.codepilot.toolresult.ContentReplacementState parentState,
            com.codepilot.tool.runtime.CancellationToken cancellationToken
    ) {
        return spawnSubAgent(client, registry, protocol, cfg, spec, prompt, parentState,
                cancellationToken, null);
    }

    public String spawnSubAgent(
            com.codepilot.llm.LlmClient client,
            com.codepilot.tool.ToolRegistry registry,
            String protocol,
            com.codepilot.config.ProviderConfig cfg,
            SubAgentSpec spec,
            String prompt,
            com.codepilot.toolresult.ContentReplacementState parentState,
            com.codepilot.tool.runtime.CancellationToken cancellationToken,
            com.codepilot.permission.PermissionChecker permissionChecker
    ) {
        String taskId = createTask(spec.name() + ": " + truncate(prompt, 50));

        Thread thread = Thread.startVirtualThread(() -> {
            com.codepilot.tool.ToolRegistry subRegistry = ToolFilter.filterForAgent(registry, spec);
            var subAgent = new com.codepilot.agent.Agent(client, subRegistry, protocol, cfg);
            if (permissionChecker != null) subAgent.setChecker(permissionChecker);
            subAgent.setProfile(com.codepilot.agent.profile.AgentProfiles.forSubAgent(spec.name()));
            attachAgent(taskId, subAgent);
            int maxTurns = spec.maxTurns() > 0 ? spec.maxTurns() : 200;
            subAgent.setMaxIterations(maxTurns);
            if (parentState != null) {
                subAgent.setReplacementState(parentState.copy());
            }

            var conv = new com.codepilot.conversation.ConversationManager();
            if (spec.systemPromptOverride() != null && !spec.systemPromptOverride().isEmpty()) {
                conv.addSystemReminder(spec.systemPromptOverride());
            }
            conv.addUserMessage(prompt);

            var output = new StringBuilder();
            BlockingQueue<AgentEvent> queue = subAgent.run(conv);

            long eventDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (!Thread.currentThread().isInterrupted()) {
                if (cancellationToken.isCancelled()) {
                    subAgent.cancel();
                    cancelTask(taskId);
                    return;
                }
                AgentEvent event;
                try {
                    event = queue.poll(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    subAgent.cancel();
                    Thread.currentThread().interrupt();
                    setFailed(taskId, "Interrupted");
                    return;
                }
                if (event == null) {
                    if (System.nanoTime() < eventDeadline) continue;
                    subAgent.cancel();
                    setFailed(taskId, "Timeout");
                    return;
                }
                eventDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);

                switch (event) {
                    case AgentEvent.StreamText st -> output.append(st.text());
                    case AgentEvent.ErrorEvent err -> {
                        setFailed(taskId, err.message());
                        return;
                    }
                    case AgentEvent.LoopComplete lc -> {
                        setCompleted(taskId, output.toString().isEmpty()
                                ? "(agent produced no output)" : output.toString());
                        return;
                    }
                    default -> {}
                }
            }
        });

        setRunning(taskId, thread);
        return taskId;
    }

    private static String truncate(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }
}
