package com.codepilot.task;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TaskListCoordinationTest {
    @TempDir Path tempDir;

    @Test
    void concurrentAgentsClaimEachTaskExactlyOnce() throws Exception {
        TaskList seed = new TaskList("coordination", tempDir.toString());
        for (int index = 0; index < 64; index++) {
            seed.create("task-" + index, "work", "Working", Map.of());
        }
        Set<String> claimedIds = ConcurrentHashMap.newKeySet();
        AtomicInteger duplicateClaims = new AtomicInteger();

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int worker = 0; worker < 8; worker++) {
                String owner = "agent-" + worker;
                futures.add(workers.submit(() -> {
                    TaskList view = new TaskList("coordination", tempDir.toString());
                    while (true) {
                        var task = view.claimNextReady(owner);
                        if (task.isEmpty()) return;
                        if (!claimedIds.add(task.get().getId())) duplicateClaims.incrementAndGet();
                    }
                }));
            }
            for (var future : futures) future.get();
        }

        assertEquals(64, claimedIds.size());
        assertEquals(0, duplicateClaims.get());
        assertEquals(64, seed.list().stream()
                .filter(task -> TaskList.Status.IN_PROGRESS.value().equals(task.getStatus()))
                .count());
    }

    @Test
    void blockedTaskBecomesClaimableOnlyAfterDependencyCompletes() {
        TaskList tasks = new TaskList("dag", tempDir.toString());
        TaskList.Task root = tasks.create("root", "first", "Running root", Map.of());
        TaskList.Task child = tasks.create("child", "second", "Running child", Map.of());
        tasks.update(child.getId(), Map.of("addBlockedBy", java.util.List.of(root.getId())));

        assertEquals(Set.of(root.getId()), tasks.readyTasks().stream()
                .map(TaskList.Task::getId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(root.getId(), tasks.claimNextReady("agent-a").orElseThrow().getId());
        assertTrue(tasks.claimNextReady("agent-b").isEmpty());

        tasks.update(root.getId(), Map.of("status", TaskList.Status.COMPLETED.value()));
        assertEquals(child.getId(), tasks.claimNextReady("agent-b").orElseThrow().getId());
    }

    @Test
    void rejectsDependencyCycles() {
        TaskList tasks = new TaskList("cycle", tempDir.toString());
        var first = tasks.create("first", "work", "Working", Map.of());
        var second = tasks.create("second", "work", "Working", Map.of());
        tasks.update(second.getId(), Map.of("addBlockedBy", java.util.List.of(first.getId())));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> tasks.update(first.getId(),
                        Map.of("addBlockedBy", java.util.List.of(second.getId()))));
        assertTrue(error.getMessage().contains("cycle"));
    }
}
