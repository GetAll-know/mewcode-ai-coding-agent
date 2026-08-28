package com.codepilot.benchmark;

import com.codepilot.runtime.plugin.*;
import com.codepilot.session.event.*;
import com.codepilot.session.event.projection.ModelHistoryProjection;
import com.codepilot.telemetry.TelemetryCollector;
import com.codepilot.tool.*;
import com.codepilot.tool.runtime.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class HarnessPerformanceBenchmark {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codepilot-harness-benchmark-");
        try {
            long[] plugin = pluginColdStart(100);
            SessionResult session = sessionAppend(root.resolve("events.jsonl"), 5_000);
            ProjectionResult projection = projection(2_000);
            ToolResultMetric tool = toolOverhead(20_000);
            MigrationResult migration = sessionMigrationComparison(root.resolve("migration"), 50);
            String report = """
                    # Harness runtime performance benchmark

                    - Generated: %s
                    - Java: %s
                    - OS: %s %s
                    - Logical processors: %d

                    | Area | Sample | Result |
                    | --- | --- | --- |
                    | Plugin cold mount+close | 100 iterations | p50 %.3f ms, p95 %.3f ms |
                    | SessionEvent append | 5,000 events | %.0f events/s, %,d bytes |
                    | Full ModelHistory projection | 2,000 events | %.3f ms |
                    | Incremental Telemetry projection | 2,000 events | %.3f ms |
                    | ToolRuntime overhead | 20,000 no-op calls | direct %.3f us/call, pipeline %.3f us/call, overhead %.3f us/call |
                    | Ordinary session migration | 50 sessions per lane | direct p50 %.3f ms, plugin p50 %.3f ms, change %+.2f%% |
                    | Evolution disabled overhead | 50 sessions per lane | session-only p50 %.3f ms, disabled-coordinator p50 %.3f ms, change %+.2f%%; job files %d, worker-thread delta %d |
                    | Ordinary session allocation | 50 sessions per lane | direct %,d bytes/session, plugin %,d bytes/session, change %+.2f%% |
                    | Evolution disabled allocation | 50 sessions per lane | session-only %,d bytes/session, disabled-coordinator %,d bytes/session, change %+.2f%% |

                    Acceptance budgets: ordinary-session p50 <= +10%%, migrated allocation <= +20%%,
                    disabled-Evolution p50/allocation <= +5%%, and zero job files/Worker threads while disabled.
                    Decision: %s.

                    Results are local microbenchmarks, not production capacity. Timing includes JVM/runtime noise and uses fake in-process components with no network or model calls.
                    """.formatted(Instant.now(), System.getProperty("java.version"), System.getProperty("os.name"),
                    System.getProperty("os.version"), Runtime.getRuntime().availableProcessors(),
                    ms(percentile(plugin, 50)), ms(percentile(plugin, 95)), session.eventsPerSecond,
                    session.bytes, ms(projection.fullNanos), ms(projection.incrementalNanos),
                    us(tool.directNanos / 20_000.0), us(tool.pipelineNanos / 20_000.0),
                    us((tool.pipelineNanos - tool.directNanos) / 20_000.0),
                    ms(migration.directP50), ms(migration.pluginP50), migration.pluginChangePercent,
                    ms(migration.pluginP50), ms(migration.disabledP50), migration.disabledChangePercent,
                    migration.jobFiles, migration.workerThreadDelta,
                    migration.directBytesPerSession, migration.pluginBytesPerSession,
                    percent(migration.pluginBytesPerSession, migration.directBytesPerSession),
                    migration.pluginBytesPerSession, migration.disabledBytesPerSession,
                    percent(migration.disabledBytesPerSession, migration.pluginBytesPerSession),
                    migration.withinBudget() ? "accepted - all budgets passed" : "not accepted - budget exceeded");
            Path target = Path.of(System.getProperty("benchmark.report",
                    "docs/benchmarks/harness-runtime-report.md"));
            Files.createDirectories(target.toAbsolutePath().getParent());
            Files.writeString(target, report);
            System.out.println(report);
        } finally { delete(root); }
    }

    private static long[] pluginColdStart(int iterations) throws Exception {
        long[] values = new long[iterations];
        for (int i = 0; i < iterations; i++) {
            var bus = new RuntimeEventBus(); var services = new ServiceRegistry();
            var manager = new PluginManager(services, bus, ServiceScope.global("bench-" + i));
            long start = System.nanoTime(); manager.mountAll(List.of(new NoopPlugin())); manager.close();
            values[i] = System.nanoTime() - start;
        }
        return values;
    }
    private static SessionResult sessionAppend(Path path, int events) throws Exception {
        long start = System.nanoTime();
        try (var log = JsonlSessionStore.create(path, "benchmark")) {
            var recorder = new SessionEventRecorder(log);
            for (int i = 0; i < events; i++) recorder.userMessage("message-" + i, "benchmark");
            recorder.flush();
        }
        long elapsed = System.nanoTime() - start;
        return new SessionResult(events / (elapsed / 1_000_000_000.0), Files.size(path));
    }
    private static ProjectionResult projection(int events) throws Exception {
        var log = new InMemorySessionEventLog("projection"); var recorder = new SessionEventRecorder(log);
        for (int i = 0; i < events / 2; i++) {
            recorder.userMessage("u" + i, "benchmark"); recorder.assistantMessage("a" + i, List.of());
        }
        long start = System.nanoTime(); ModelHistoryProjection.project(log.events()); long full = System.nanoTime() - start;
        var collector = new TelemetryCollector(); start = System.nanoTime(); log.events().forEach(collector::accept);
        return new ProjectionResult(full, System.nanoTime() - start);
    }
    private static ToolResultMetric toolOverhead(int iterations) {
        Tool tool = new Tool() {
            public String name() { return "noop"; } public String description() { return "noop"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() { return Map.of("name", "noop", "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("ok"); }
        };
        var registry = new ToolRegistry(); registry.register(tool);
        var runtime = new ToolRuntime(registry, registry.globalScope(), null);
        long start = System.nanoTime(); for (int i = 0; i < iterations; i++) tool.execute(Map.of());
        long direct = System.nanoTime() - start;
        start = System.nanoTime();
        for (int i = 0; i < iterations; i++) runtime.execute("c" + i, null, "noop", Map.of(), "bench", CancellationToken.none());
        return new ToolResultMetric(direct, System.nanoTime() - start);
    }
    private static MigrationResult sessionMigrationComparison(Path root, int iterations) throws Exception {
        Files.createDirectories(root);
        long[] direct = new long[iterations];
        long allocationStart = allocatedBytes();
        for (int i = 0; i < iterations; i++) {
            long start = System.nanoTime();
            try (var log = JsonlSessionStore.create(root.resolve("direct-" + i + ".jsonl"), "direct-" + i)) {
                ordinarySession(new SessionEventRecorder(log), root, "direct-" + i);
            }
            direct[i] = System.nanoTime() - start;
        }
        long directBytes = perSessionAllocation(allocationStart, allocatedBytes(), iterations);
        allocationStart = allocatedBytes();
        long[] plugin = pluginSessions(root.resolve("plugin"), iterations, false);
        long pluginBytes = perSessionAllocation(allocationStart, allocatedBytes(), iterations);
        int workersBefore = evolutionWorkerThreads();
        Path disabledRoot = root.resolve("disabled");
        allocationStart = allocatedBytes();
        long[] disabled = pluginSessions(disabledRoot, iterations, true);
        long disabledBytes = perSessionAllocation(allocationStart, allocatedBytes(), iterations);
        int workersAfter = evolutionWorkerThreads();
        long directP50 = percentile(direct, 50);
        long pluginP50 = percentile(plugin, 50);
        long disabledP50 = percentile(disabled, 50);
        long jobFiles;
        try (var paths = Files.exists(disabledRoot) ? Files.walk(disabledRoot) : java.util.stream.Stream.<Path>empty()) {
            jobFiles = paths.filter(path -> path.getFileName().toString().contains("job")).count();
        }
        return new MigrationResult(directP50, pluginP50, disabledP50,
                percent(pluginP50, directP50), percent(disabledP50, pluginP50),
                jobFiles, workersAfter - workersBefore, directBytes, pluginBytes, disabledBytes);
    }
    private static long[] pluginSessions(Path root, int iterations, boolean disabledEvolution) throws Exception {
        Files.createDirectories(root);
        var services = new ServiceRegistry();
        var bus = new RuntimeEventBus();
        var scope = ServiceScope.global("session-benchmark-" + disabledEvolution);
        try (var manager = new PluginManager(services, bus, scope)) {
            var plugins = new java.util.ArrayList<CodePilotPlugin>();
            plugins.add(new com.codepilot.runtime.plugin.builtin.SessionPlugin(root.toString()));
            if (disabledEvolution) plugins.add(new com.codepilot.evolution.job.DistillationCoordinatorPlugin(
                    com.codepilot.evolution.SkillEvolutionConfig.defaults(),
                    new com.codepilot.evolution.job.DistillationJobStore(root.resolve("jobs.jsonl")), null, null));
            manager.mountAll(plugins);
            var sessions = services.findSingleton(scope, com.codepilot.runtime.spi.SessionFactory.class).orElseThrow();
            long[] values = new long[iterations];
            for (int i = 0; i < iterations; i++) {
                String id = "plugin-" + disabledEvolution + "-" + i;
                long start = System.nanoTime();
                var recorder = sessions.open(id, false);
                ordinarySession(recorder, root, id);
                sessions.close(id);
                values[i] = System.nanoTime() - start;
            }
            return values;
        }
    }
    private static void ordinarySession(SessionEventRecorder recorder, Path root, String id) throws Exception {
        recorder.sessionStarted(new SessionHeader(1, root.toString(), System.currentTimeMillis(), "", null, false));
        recorder.userMessage("inspect config", "benchmark");
        recorder.assistantMessage("configuration is valid", List.of());
        recorder.sessionEnded("completed");
        recorder.flush();
    }
    private static int evolutionWorkerThreads() {
        return (int) Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.isAlive() && thread.getName().startsWith("skill-evolution-worker"))
                .count();
    }
    private static double percent(long current, long baseline) {
        return baseline == 0 ? 0 : (current - baseline) * 100.0 / baseline;
    }
    private static long allocatedBytes() {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean allocated)
                || !allocated.isThreadAllocatedMemorySupported()) return -1;
        if (!allocated.isThreadAllocatedMemoryEnabled()) allocated.setThreadAllocatedMemoryEnabled(true);
        return allocated.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }
    private static long perSessionAllocation(long before, long after, int sessions) {
        return before < 0 || after < before ? -1 : (after - before) / sessions;
    }
    private static long percentile(long[] values, int p) {
        long[] copy = values.clone(); Arrays.sort(copy); return copy[(int) Math.ceil(copy.length * p / 100.0) - 1];
    }
    private static double ms(double nanos) { return nanos / 1_000_000.0; }
    private static double us(double nanos) { return nanos / 1_000.0; }
    private static void delete(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) { for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
    }
    private record SessionResult(double eventsPerSecond, long bytes) { }
    private record ProjectionResult(long fullNanos, long incrementalNanos) { }
    private record ToolResultMetric(long directNanos, long pipelineNanos) { }
    private record MigrationResult(long directP50, long pluginP50, long disabledP50,
                                   double pluginChangePercent, double disabledChangePercent,
                                   long jobFiles, int workerThreadDelta,
                                   long directBytesPerSession, long pluginBytesPerSession,
                                   long disabledBytesPerSession) {
        boolean withinBudget() {
            return pluginChangePercent <= 10 && disabledChangePercent <= 5
                    && percent(pluginBytesPerSession, directBytesPerSession) <= 20
                    && percent(disabledBytesPerSession, pluginBytesPerSession) <= 5
                    && jobFiles == 0 && workerThreadDelta == 0;
        }
    }
    private static final class NoopPlugin implements CodePilotPlugin {
        public PluginDescriptor descriptor() { return PluginDescriptor.of("noop", "1"); }
        public Registration mount(PluginContext context) { return Registration.noop(); }
    }
}
