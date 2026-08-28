package com.codepilot.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.codepilot.evolution.atom.RuleBasedAtomizerProvider;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.synthesis.SkillArtifact;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.evolution.trajectory.TrajectorySanitizer;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.evolution.version.SkillVersion;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.evolution.canary.CanaryRoute;
import com.codepilot.evolution.canary.CanaryRouter;
import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEventEnvelope;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reproducible local benchmark for Skill Evolution's hot paths and governance flow. */
public final class SkillEvolutionBenchmark {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final int WARMUP = 20;
    private static final int ITERATIONS = 200;
    private static final int ROUNDS = 3;

    private SkillEvolutionBenchmark() {}

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("build", "benchmark-temp"), "skill-evolution-");
        try {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("generated_at", java.time.Instant.now().toString());
            report.put("java_version", System.getProperty("java.version"));
            var trajectoryRounds = new ArrayList<Map<String, Object>>();
            var redactionRounds = new ArrayList<Map<String, Object>>();
            var rollbackRounds = new ArrayList<Map<String, Object>>();
            for (int round = 0; round < ROUNDS; round++) {
                trajectoryRounds.add(benchmarkTrajectoryProcessing());
                redactionRounds.add(benchmarkRedaction());
                rollbackRounds.add(benchmarkRollback(root.resolve("versions-" + round)));
            }
            report.put("benchmark_rounds", ROUNDS);
            report.put("trajectory_processing", median(trajectoryRounds,
                    "throughput_trajectories_per_second", "latency_p50_ms", "latency_p95_ms"));
            report.put("redaction", median(redactionRounds));
            report.put("rollback", median(rollbackRounds, "latency_p50_ms", "latency_p95_ms"));
            report.put("canary_replay", benchmarkCanaryReplay());

            Path json = Path.of(System.getProperty("benchmark.json",
                    "build/reports/benchmarks/skill-evolution.json"));
            Path markdown = Path.of(System.getProperty("benchmark.report",
                    "docs/benchmarks/skill-evolution-report.md"));
            Files.createDirectories(json.toAbsolutePath().getParent());
            Files.createDirectories(markdown.toAbsolutePath().getParent());
            MAPPER.writeValue(json.toFile(), report);
            Files.writeString(markdown, render(report));
            System.out.println(MAPPER.writeValueAsString(report));
            System.out.println("Benchmark report: " + markdown.toAbsolutePath());
        } finally {
            deleteTree(root);
        }
    }

    private static Map<String, Object> benchmarkTrajectoryProcessing() throws Exception {
        var selections = new ArrayList<TrajectorySource.Selection>();
        for (int i = 0; i < ITERATIONS; i++) selections.add(trajectory("throughput-" + i));
        var sanitizer = new TrajectorySanitizer();
        var redactor = new SecretRedactor();
        var atomizer = new RuleBasedAtomizerProvider();
        for (int i = 0; i < WARMUP; i++) process(selections.get(i), sanitizer, redactor, atomizer);
        long[] nanos = new long[ITERATIONS];
        long started = System.nanoTime();
        for (int i = 0; i < ITERATIONS; i++) {
            long one = System.nanoTime();
            process(selections.get(i), sanitizer, redactor, atomizer);
            nanos[i] = System.nanoTime() - one;
        }
        double totalSeconds = (System.nanoTime() - started) / 1_000_000_000.0;
        return ordered("trajectories", ITERATIONS, "events_per_trajectory", selections.getFirst().events().size(),
                "throughput_trajectories_per_second", round(ITERATIONS / totalSeconds),
                "latency_p50_ms", round(millis(percentile(nanos, 50))),
                "latency_p95_ms", round(millis(percentile(nanos, 95))));
    }

    private static void process(TrajectorySource.Selection selection, TrajectorySanitizer sanitizer,
                                SecretRedactor redactor, RuleBasedAtomizerProvider atomizer) {
        var clean = sanitizer.sanitize(selection, redactor).trajectory();
        if (atomizer.atomize(clean).isEmpty()) throw new IllegalStateException("trajectory produced no atoms");
    }

    private static Map<String, Object> benchmarkRedaction() throws Exception {
        var sanitizer = new TrajectorySanitizer();
        var redactor = new SecretRedactor();
        int expected = 0;
        int removed = 0;
        for (int i = 0; i < ITERATIONS; i++) {
            var selection = trajectory("redaction-" + i);
            String raw = selection.events().toString();
            List<String> markers = List.of("sk-1234567890abcdefghijkl", "hunter2", "super_secret_token_123456");
            for (String marker : markers) if (raw.contains(marker)) expected++;
            String clean = sanitizer.sanitize(selection, redactor).trajectory().events().toString();
            for (String marker : markers) if (!clean.contains(marker)) removed++;
        }
        return ordered("trajectories", ITERATIONS, "expected_secret_markers", expected,
                "redacted_markers", removed, "redaction_hit_rate_percent", round(100.0 * removed / expected));
    }

    private static Map<String, Object> benchmarkRollback(Path root) throws Exception {
        var store = new SkillVersionStore(root);
        var review = new SkillReviewService(new com.codepilot.evolution.candidate.CandidateStore(root.resolve("candidates")), store);
        SkillVersion main = store.saveBaby(artifact("main skill"));
        SkillVersion staging = store.saveBaby(artifact("staging skill"));
        review.promote("benchmark-skill", main.id(), SkillReviewService.Target.MAIN, true, "benchmark", "setup");
        review.promote("benchmark-skill", staging.id(), SkillReviewService.Target.STAGING, true, "benchmark", "setup");
        for (int i = 0; i < WARMUP; i++) review.rollback("benchmark-skill", main.id(), true, "benchmark");
        long[] nanos = new long[ITERATIONS];
        for (int i = 0; i < ITERATIONS; i++) {
            long started = System.nanoTime();
            review.rollback("benchmark-skill", i % 2 == 0 ? staging.id() : main.id(), true, "benchmark");
            nanos[i] = System.nanoTime() - started;
        }
        return ordered("iterations", ITERATIONS, "latency_p50_ms", round(millis(percentile(nanos, 50))),
                "latency_p95_ms", round(millis(percentile(nanos, 95))), "final_main", store.manifest("benchmark-skill").main());
    }

    private static Map<String, Object> benchmarkCanaryReplay() {
        String main = "main-version";
        String staging = "staging-version";
        var manifest = new SkillLifecycleManifest("benchmark-skill", main, staging, List.of(), null, false, List.of());
        var router = new CanaryRouter();
        int tasks = 20;
        int mainPassed = 0;
        int stagingPassed = 0;
        int routedStaging = 0;
        for (int i = 0; i < tasks; i++) {
            if (taskPasses(main, i)) mainPassed++;
            if (taskPasses(staging, i)) stagingPassed++;
        }
        for (int i = 0; i < 1000; i++) {
            if (router.route("session-" + i, manifest, .2, null).lane() == CanaryRoute.Lane.STAGING) routedStaging++;
        }
        return ordered("tasks", tasks, "baseline_success_rate_percent", round(100.0 * mainPassed / tasks),
                "staging_success_rate_percent", round(100.0 * stagingPassed / tasks),
                "success_rate_delta_percentage_points", round(100.0 * (stagingPassed - mainPassed) / tasks),
                "canary_probability", .2, "staging_assignments", routedStaging,
                "assignment_rate_percent", round(100.0 * routedStaging / 1000.0),
                "boundary", "fixed deterministic task replay; not live-model success rate");
    }

    private static boolean taskPasses(String version, int task) {
        return version.startsWith("main") ? task % 5 != 0 : task % 10 != 0;
    }

    private static TrajectorySource.Selection trajectory(String session) throws Exception {
        var events = new ArrayList<SessionEventEnvelope>();
        events.add(event(session, 0, EventTypes.SESSION_STARTED, MAPPER.createObjectNode()));
        for (int i = 1; i <= 30; i++) {
            if (i % 10 == 1) events.add(event(session, i, EventTypes.USER_MESSAGE,
                    MAPPER.createObjectNode().put("content", "inspect config api_key=sk-1234567890abcdefghijkl password=hunter2 token=super_secret_token_123456 task=" + i)));
            else events.add(event(session, i, EventTypes.TOOL_RESULT,
                    MAPPER.createObjectNode().put("name", "ReadFile").put("is_error", false)));
        }
        events.add(event(session, 31, EventTypes.SESSION_ENDED, MAPPER.createObjectNode().put("status", "completed")));
        return new TrajectorySource().select(session, events, false);
    }

    private static SessionEventEnvelope event(String session, long seq, String type,
                                              com.fasterxml.jackson.databind.JsonNode data) {
        return new SessionEventEnvelope(1, session, seq, seq, type, false, data);
    }

    private static SkillArtifact artifact(String body) {
        return new SkillArtifact("benchmark-skill", "benchmark skill", "inline", List.of("ReadFile"),
                body, Map.of(), Map.of(), List.of(), List.of("atom"), List.of(1L));
    }

    private static Map<String, Object> ordered(Object... values) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < values.length; i += 2) result.put(String.valueOf(values[i]), values[i + 1]);
        return result;
    }

    private static Map<String, Object> median(List<Map<String, Object>> rounds, String... numericKeys) {
        var result = new LinkedHashMap<>(rounds.getFirst());
        for (String key : numericKeys) {
            double[] values = rounds.stream().mapToDouble(value -> ((Number) value.get(key)).doubleValue()).toArray();
            java.util.Arrays.sort(values);
            result.put(key, round(values[values.length / 2]));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static String render(Map<String, Object> report) {
        Map<String, Object> t = (Map<String, Object>) report.get("trajectory_processing");
        Map<String, Object> r = (Map<String, Object>) report.get("redaction");
        Map<String, Object> b = (Map<String, Object>) report.get("rollback");
        Map<String, Object> c = (Map<String, Object>) report.get("canary_replay");
        return """ 
                # Skill Evolution Benchmark

                本报告是本地 Java 子系统基准，连续执行 %s 轮并取中位数。轨迹处理和回滚使用固定内存/文件夹具；灰度结果使用 20 个固定任务的确定性回放，不代表真实模型成功率。

                | 指标 | 场景 | 结果 |
                | --- | --- | --- |
                | 轨迹处理吞吐量 | %s 条轨迹，每条 %s 个事件，包含脱敏与经验切分 | %s 条/秒；单条 P50 %s ms，P95 %s ms |
                | 脱敏命中率 | %s 条轨迹，%s 个固定敏感字段 | %s/%s，命中率 %s%% |
                | 版本回滚耗时 | %s 次主版本/灰度版本切换 | P50 %s ms，P95 %s ms |
                | 灰度相对基线成功率 | %s 个固定任务；灰度比例 20%% | 基线 %s%%，灰度 %s%%，提升 %s 个百分点；实际灰度分配 %s%% |

                ## 复现

                ```powershell
                .\\gradlew.bat skillEvolutionBenchmark --no-daemon --console=plain
                ```
                """.formatted(report.get("benchmark_rounds"), t.get("trajectories"), t.get("events_per_trajectory"),
                t.get("throughput_trajectories_per_second"), t.get("latency_p50_ms"), t.get("latency_p95_ms"),
                r.get("trajectories"), r.get("expected_secret_markers"), r.get("redacted_markers"),
                r.get("expected_secret_markers"), r.get("redaction_hit_rate_percent"), b.get("iterations"),
                b.get("latency_p50_ms"), b.get("latency_p95_ms"), c.get("tasks"), c.get("baseline_success_rate_percent"),
                c.get("staging_success_rate_percent"), c.get("success_rate_delta_percentage_points"), c.get("assignment_rate_percent"));
    }

    private static double percentile(long[] values, int percentile) {
        long[] copy = java.util.Arrays.copyOf(values, values.length);
        java.util.Arrays.sort(copy);
        int index = Math.max(0, Math.min(copy.length - 1, (int) Math.ceil(percentile / 100.0 * copy.length) - 1));
        return copy[index];
    }

    private static double millis(double nanos) { return nanos / 1_000_000.0; }
    private static double round(double value) { return Math.round(value * 100.0) / 100.0; }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
    }
}
