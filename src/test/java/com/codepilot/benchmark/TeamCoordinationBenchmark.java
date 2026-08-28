package com.codepilot.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.codepilot.task.TaskList;
import com.codepilot.worktree.WorktreeConflictDetector;
import com.codepilot.worktree.WorktreeManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

public final class TeamCoordinationBenchmark {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private TeamCoordinationBenchmark() {}

    public static void main(String[] args) throws Exception {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generated_at", Instant.now().toString());
        report.put("java_version", System.getProperty("java.version"));
        report.put("processors", Runtime.getRuntime().availableProcessors());
        report.put("parallel_task_execution", benchmarkParallelExecution());
        report.put("atomic_task_claim", benchmarkAtomicClaim());
        report.put("dependency_readiness", benchmarkDependencyReadiness());
        report.put("worktree_merge_gate", benchmarkWorktreeMergeGate());

        Path jsonPath = Path.of(System.getProperty("benchmark.json",
                "build/reports/benchmarks/team-coordination.json"));
        Path markdownPath = Path.of(System.getProperty("benchmark.report",
                "docs/benchmarks/team-coordination-report.md"));
        Files.createDirectories(jsonPath.toAbsolutePath().getParent());
        Files.createDirectories(markdownPath.toAbsolutePath().getParent());
        MAPPER.writeValue(jsonPath.toFile(), report);
        Files.writeString(markdownPath, render(report), StandardCharsets.UTF_8);
        System.out.println(MAPPER.writeValueAsString(report));
    }

    private static Map<String, Object> benchmarkParallelExecution() throws Exception {
        int iterations = 12;
        int taskCount = 8;
        int workerCount = 8;
        int delayMillis = 50;
        long[] serial = new long[iterations];
        long[] parallel = new long[iterations];
        int completedRuns = 0;
        int observedPeak = 0;

        for (int iteration = 0; iteration < iterations; iteration++) {
            long serialStarted = System.nanoTime();
            for (int task = 0; task < taskCount; task++) {
                LockSupport.parkNanos(delayMillis * 1_000_000L);
            }
            serial[iteration] = System.nanoTime() - serialStarted;

            Path root = benchmarkTemp("team-parallel-");
            try {
                TaskList seed = new TaskList("tasks", root.toString());
                for (int task = 0; task < taskCount; task++) {
                    seed.create("task-" + task, "benchmark", "Running", Map.of());
                }
                AtomicInteger active = new AtomicInteger();
                AtomicInteger peak = new AtomicInteger();
                long started = System.nanoTime();
                try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                    var futures = new ArrayList<java.util.concurrent.Future<?>>();
                    for (int worker = 0; worker < workerCount; worker++) {
                        String owner = "agent-" + worker;
                        futures.add(executor.submit(() -> {
                            TaskList view = new TaskList("tasks", root.toString());
                            while (true) {
                                var claimed = view.claimNextReady(owner);
                                if (claimed.isEmpty()) return;
                                int now = active.incrementAndGet();
                                peak.accumulateAndGet(now, Math::max);
                                LockSupport.parkNanos(delayMillis * 1_000_000L);
                                active.decrementAndGet();
                                view.update(claimed.get().getId(),
                                        Map.of("status", TaskList.Status.COMPLETED.value()));
                            }
                        }));
                    }
                    for (var future : futures) future.get();
                }
                parallel[iteration] = System.nanoTime() - started;
                observedPeak = Math.max(observedPeak, peak.get());
                if (seed.list().stream().allMatch(task ->
                        TaskList.Status.COMPLETED.value().equals(task.getStatus()))) {
                    completedRuns++;
                }
            } finally {
                deleteRecursively(root);
            }
        }
        double serialP50 = millis(percentile(serial, 50));
        double parallelP50 = millis(percentile(parallel, 50));
        require(completedRuns == iterations, "All parallel task runs must complete");
        return map(
                "scenario", "8 independent 50 ms tasks claimed by 8 agents",
                "iterations", iterations,
                "serial_p50_ms", round(serialP50),
                "parallel_p50_ms", round(parallelP50),
                "speedup_x", round(serialP50 / parallelP50),
                "time_reduction_percent", round((1.0 - parallelP50 / serialP50) * 100.0),
                "observed_peak_concurrency", observedPeak,
                "completion_rate_percent", round(100.0 * completedRuns / iterations));
    }

    private static Map<String, Object> benchmarkAtomicClaim() throws Exception {
        int iterations = 12;
        int taskCount = 64;
        int workerCount = 8;
        long[] wallTimes = new long[iterations];
        int exactRuns = 0;
        int duplicateClaims = 0;

        for (int iteration = 0; iteration < iterations; iteration++) {
            Path root = benchmarkTemp("team-claim-");
            try {
                TaskList seed = new TaskList("tasks", root.toString());
                for (int task = 0; task < taskCount; task++) {
                    seed.create("task-" + task, "benchmark", "Claiming", Map.of());
                }
                Set<String> ids = ConcurrentHashMap.newKeySet();
                AtomicInteger duplicates = new AtomicInteger();
                long started = System.nanoTime();
                try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                    var futures = new ArrayList<java.util.concurrent.Future<?>>();
                    for (int worker = 0; worker < workerCount; worker++) {
                        String owner = "agent-" + worker;
                        futures.add(executor.submit(() -> {
                            TaskList view = new TaskList("tasks", root.toString());
                            while (true) {
                                var claimed = view.claimNextReady(owner);
                                if (claimed.isEmpty()) return;
                                if (!ids.add(claimed.get().getId())) duplicates.incrementAndGet();
                            }
                        }));
                    }
                    for (var future : futures) future.get();
                }
                wallTimes[iteration] = System.nanoTime() - started;
                duplicateClaims += duplicates.get();
                if (ids.size() == taskCount && duplicates.get() == 0) exactRuns++;
            } finally {
                deleteRecursively(root);
            }
        }
        require(exactRuns == iterations && duplicateClaims == 0,
                "Atomic claims must be exactly-once");
        return map(
                "scenario", "8 agents concurrently claim 64 persisted tasks",
                "iterations", iterations,
                "tasks_per_iteration", taskCount,
                "agents", workerCount,
                "exact_once_rate_percent", round(100.0 * exactRuns / iterations),
                "duplicate_claims", duplicateClaims,
                "wall_time_p50_ms", round(millis(percentile(wallTimes, 50))),
                "wall_time_p95_ms", round(millis(percentile(wallTimes, 95))));
    }

    private static Map<String, Object> benchmarkDependencyReadiness() throws Exception {
        int iterations = 100;
        int passed = 0;
        Path root = benchmarkTemp("team-dag-");
        try {
            for (int iteration = 0; iteration < iterations; iteration++) {
                TaskList tasks = new TaskList("dag-" + iteration, root.toString());
                var rootTask = tasks.create("root", "first", "Running", Map.of());
                var child = tasks.create("child", "second", "Running", Map.of());
                tasks.update(child.getId(), Map.of("addBlockedBy", List.of(rootTask.getId())));
                boolean blocked = tasks.readyTasks().stream()
                        .noneMatch(task -> task.getId().equals(child.getId()));
                tasks.update(rootTask.getId(), Map.of("status", TaskList.Status.COMPLETED.value()));
                boolean unblocked = tasks.readyTasks().stream()
                        .anyMatch(task -> task.getId().equals(child.getId()));
                if (blocked && unblocked) passed++;
            }
        } finally {
            deleteRecursively(root);
        }
        require(passed == iterations, "Dependency readiness outcomes must be correct");
        return map("scenarios", iterations, "passed", passed,
                "accuracy_percent", round(100.0 * passed / iterations));
    }

    private static Map<String, Object> benchmarkWorktreeMergeGate() throws Exception {
        int count = 8;
        Path root = benchmarkTemp("merge-gate-");
        Path repo = root.resolve("repo");
        Files.createDirectories(repo);
        WorktreeManager manager = null;
        try {
            git(repo, "init");
            git(repo, "config", "user.email", "benchmark@example.com");
            git(repo, "config", "user.name", "CodePilot Benchmark");
            Files.writeString(repo.resolve("shared.txt"), "base", StandardCharsets.UTF_8);
            git(repo, "add", "shared.txt");
            git(repo, "commit", "-m", "base");
            String base = git(repo, "rev-parse", "HEAD").strip();
            manager = new WorktreeManager(repo.toString(), List.of(), 24);
            List<WorktreeConflictDetector.ChangeSet> sets = new ArrayList<>();
            long started = System.nanoTime();
            for (int index = 0; index < count; index++) {
                var info = manager.create("agent-" + index, root.resolve("wt-" + index));
                Files.writeString(Path.of(info.path()).resolve("shared.txt"),
                        "agent-" + index, StandardCharsets.UTF_8);
                sets.add(WorktreeConflictDetector.inspect(info.branch(), info.path(), base));
            }
            var report = WorktreeConflictDetector.detect(sets);
            double latencyMs = millis(System.nanoTime() - started);
            int participants = report.conflictingPaths().getOrDefault("shared.txt", List.of()).size();
            require(report.inspectionComplete() && !report.safeToMerge() && participants == count,
                    "Merge gate must detect the shared write set");
            require("base".equals(Files.readString(repo.resolve("shared.txt"))),
                    "Parent working tree must remain unchanged");
            return map(
                    "worktrees", count,
                    "inspection_complete", true,
                    "conflict_detected", true,
                    "conflicting_path", "shared.txt",
                    "conflicting_participants", participants,
                    "parent_unchanged", true,
                    "create_and_inspect_ms", round(latencyMs));
        } finally {
            if (manager != null) manager.removeAll();
            deleteRecursively(root);
        }
    }

    @SuppressWarnings("unchecked")
    private static String render(Map<String, Object> report) {
        Map<String, Object> parallel = (Map<String, Object>) report.get("parallel_task_execution");
        Map<String, Object> claims = (Map<String, Object>) report.get("atomic_task_claim");
        Map<String, Object> dependencies = (Map<String, Object>) report.get("dependency_readiness");
        Map<String, Object> conflicts = (Map<String, Object>) report.get("worktree_merge_gate");
        return """
                # CodePilot Team Coordination Benchmark

                | Area | Scenario | Result |
                | --- | --- | --- |
                | Parallel task execution | 8 independent 50 ms tasks, 8 agents | P50 %s -> %s ms, %sx speedup, %s%% time reduction |
                | Atomic task claim | 8 agents claim 64 tasks | exact-once %s%%, duplicate claims %s, P95 %s ms |
                | Dependency readiness | %s blocked/unblocked scenarios | %s/%s passed, %s%% accuracy |
                | Worktree merge gate | 8 worktrees modify the same path | conflict detected across %s/8 worktrees, parent unchanged: %s |

                These are local subsystem benchmarks. Simulated 50 ms tasks are not real LLM completion latency, and file-level conflict detection is not semantic conflict resolution.
                """.formatted(
                parallel.get("serial_p50_ms"), parallel.get("parallel_p50_ms"),
                parallel.get("speedup_x"), parallel.get("time_reduction_percent"),
                claims.get("exact_once_rate_percent"), claims.get("duplicate_claims"),
                claims.get("wall_time_p95_ms"), dependencies.get("scenarios"),
                dependencies.get("passed"), dependencies.get("scenarios"),
                dependencies.get("accuracy_percent"), conflicts.get("conflicting_participants"),
                conflicts.get("parent_unchanged"));
    }

    private static String git(Path cwd, String... args) throws Exception {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) {
            process.destroyForcibly();
            throw new IOException("git failed: " + output);
        }
        return output;
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted((a, b) -> b.compareTo(a)).toList()) {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private static Path benchmarkTemp(String prefix) throws IOException {
        Path base = Path.of("build", "benchmark-temp");
        Files.createDirectories(base);
        return Files.createTempDirectory(base, prefix).toAbsolutePath().normalize();
    }

    private static long percentile(long[] values, int p) {
        long[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[Math.max(0, (int) Math.ceil(p / 100.0 * copy.length) - 1)];
    }

    private static double millis(long nanos) { return nanos / 1_000_000.0; }
    private static double round(double value) { return Math.round(value * 100.0) / 100.0; }
    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            result.put(String.valueOf(entries[index]), entries[index + 1]);
        }
        return result;
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
