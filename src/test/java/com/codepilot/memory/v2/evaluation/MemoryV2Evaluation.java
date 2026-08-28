package com.codepilot.memory.v2.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.retrieval.ConservativeTokenEstimator;
import com.codepilot.memory.v2.retrieval.DeterministicTokenizer;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Reproducible, model-free comparison of context selection behavior on one shared scenario set. */
public final class MemoryV2Evaluation {
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    private static final int MEASURED_RUNS = 200;
    private static final RetrievalBudget BUDGET = new RetrievalBudget(1_200, 500, 300, 5,
            Duration.ofMillis(250));

    public enum Mode { NO_MEMORY, LEGACY, V2 }
    public record EvaluationResult(String fixtureVersion, List<ModeResult> modes) { }
    public record ModeResult(Mode mode, int passed, int total, int negativeTransfers,
                             double averageTokens, double p95LatencyMillis, List<ScenarioResult> scenarios) { }
    public record ScenarioResult(String id, String category, boolean passed, int tokens,
                                 double p95LatencyMillis, String failureReason) { }

    public static void main(String[] args) throws Exception {
        EvaluationResult result = run();
        Path report = Path.of(System.getProperty("memory.eval.report",
                "docs/benchmarks/memory-v2-offline-evaluation.md"));
        Files.createDirectories(report.toAbsolutePath().getParent());
        Files.writeString(report, markdown(result));
        System.out.println("Memory V2 evaluation report: " + report.toAbsolutePath());
    }

    public static EvaluationResult run() throws Exception {
        FixtureSet fixture = load();
        var modeResults = new ArrayList<ModeResult>();
        for (Mode mode : Mode.values()) modeResults.add(evaluate(mode, fixture.scenarios()));
        return new EvaluationResult(fixture.schemaVersion(), List.copyOf(modeResults));
    }

    private static ModeResult evaluate(Mode mode, List<Scenario> scenarios) {
        var results = new ArrayList<ScenarioResult>();
        for (Scenario scenario : scenarios) results.add(evaluate(mode, scenario));
        int passed = (int) results.stream().filter(ScenarioResult::passed).count();
        int negativeTransfers = (int) results.stream().filter(result ->
                result.category().equals("NEGATIVE_TRANSFER") && !result.passed()).count();
        double averageTokens = results.stream().mapToInt(ScenarioResult::tokens).average().orElse(0);
        double p95 = results.stream().mapToDouble(ScenarioResult::p95LatencyMillis).max().orElse(0);
        return new ModeResult(mode, passed, results.size(), negativeTransfers, averageTokens, p95,
                List.copyOf(results));
    }

    private static ScenarioResult evaluate(Mode mode, Scenario scenario) {
        for (int index = 0; index < 20; index++) render(mode, scenario);
        var latencies = new ArrayList<Long>(MEASURED_RUNS);
        Rendered last = null;
        for (int index = 0; index < MEASURED_RUNS; index++) {
            long started = System.nanoTime();
            last = render(mode, scenario);
            latencies.add(System.nanoTime() - started);
        }
        latencies.sort(Long::compareTo);
        double p95 = latencies.get((int) Math.ceil(latencies.size() * .95) - 1) / 1_000_000.0;
        String failure = validate(last.content(), scenario.required(), scenario.forbidden());
        return new ScenarioResult(scenario.id(), scenario.category(), failure.isEmpty(), last.tokens(), p95, failure);
    }

    private static Rendered render(Mode mode, Scenario scenario) {
        return switch (mode) {
            case NO_MEMORY -> new Rendered("", 0);
            case LEGACY -> {
                String content = scenario.memories().stream().map(MemoryFixture::content)
                        .reduce((left, right) -> left + "\n" + right).orElse("");
                yield new Rendered(content, new ConservativeTokenEstimator().estimate(content));
            }
            case V2 -> renderV2(scenario);
        };
    }

    private static Rendered renderV2(Scenario scenario) {
        List<MemoryRecord> records = scenario.memories().stream().map(item -> record(scenario, item)).toList();
        var store = new FixtureStore(records);
        var retriever = new LexicalMemoryRetriever(store, Clock.fixed(NOW, ZoneOffset.UTC),
                new DeterministicTokenizer(), new ConservativeTokenEstimator());
        WorkingMemorySnapshot working = scenario.workingSummary().isBlank()
                ? WorkingMemorySnapshot.empty()
                : new WorkingMemorySnapshot(scenario.workingSummary(), List.of(), List.of(), List.of(), Map.of(), true);
        var service = new MemoryContextService(retriever, (session, turn) -> working);
        var query = new MemoryQuery(scenario.profileId(), scenario.projectId(), "eval-agent", "eval-session",
                scenario.id(), scenario.query(), working, List.of(), Set.of(), Set.of(), Set.copyOf(scenario.visibleKeys()),
                4_000);
        MemoryContext context = service.prepare(query, BUDGET);
        return new Rendered(context.rendered(), context.tokenCount());
    }

    private static MemoryRecord record(Scenario scenario, MemoryFixture fixture) {
        UUID id = UUID.fromString(fixture.id());
        MemoryScope scope = MemoryScope.valueOf(fixture.scope());
        String scopeKey = scope == MemoryScope.USER ? "profile:" + scenario.profileId() + ":user"
                : "profile:" + scenario.profileId() + ":project:" + fixture.projectId();
        var evidence = new EvidenceRef("e-" + id, "fixture-session", List.of(1L), "USER_MESSAGE",
                "fixture-v1", "", "evidence-" + id, EvidenceStatus.ACTIVE);
        Map<String, String> metadata = fixture.type().equals("PREFERENCE") || fixture.type().equals("CONSTRAINT")
                ? Map.of("fixed", "true") : Map.of();
        return new MemoryRecord(id, 1, scope, scopeKey, MemoryType.valueOf(fixture.type()),
                MemoryStatus.valueOf(fixture.status()), fixture.key(), fixture.content(), fixture.key(), .9, .95,
                NOW.minusSeconds(60), null, NOW.minusSeconds(60), NOW.minusSeconds(60), null, 0,
                List.of(evidence), List.of(), Sensitivity.INTERNAL, "content-" + id, metadata);
    }

    private static String validate(String content, List<String> required, List<String> forbidden) {
        for (String value : required) if (!content.contains(value)) return "missing-required-content";
        for (String value : forbidden) if (content.contains(value)) return "forbidden-content-injected";
        return "";
    }

    private static FixtureSet load() throws Exception {
        try (InputStream input = MemoryV2Evaluation.class.getResourceAsStream(
                "/memory-v2/evaluation-fixtures.json")) {
            if (input == null) throw new IllegalStateException("evaluation fixture is missing");
            return new ObjectMapper().readValue(input, FixtureSet.class);
        }
    }

    private static String markdown(EvaluationResult result) {
        StringBuilder text = new StringBuilder("# Memory V2 统一离线评测报告\n\n")
                .append("- Fixture：`").append(result.fixtureVersion()).append("`\n")
                .append("- 每个场景预热 20 次，实测 200 次；延迟取第 95 百分位。\n")
                .append("- 令牌量由当前保守估算器对真实注入文本计量；三组均无模型调用，因此模型费用为 0。\n")
                .append("- 成功率是确定性上下文选择代理指标，不等同于真实模型端到端任务成功率。\n\n")
                .append("## 组别定义\n\n")
                .append("- 无记忆：不注入工作记忆或长期记忆。\n")
                .append("- 旧实现：复现启动阶段不分作用域和状态的全量长期记忆注入；本报告不测旁路模型召回。\n")
                .append("- V2：直接执行当前 `MemoryContextService`、本地词法召回、作用域/状态过滤和工作记忆投影。\n\n")
                .append("## 汇总\n\n")
                .append("| 组别 | 通过场景 | 负迁移数 | 平均注入令牌 | 最差场景第 95 百分位延迟 |\n")
                .append("| --- | ---: | ---: | ---: | ---: |\n");
        for (ModeResult mode : result.modes()) {
            text.append("| ").append(label(mode.mode())).append(" | ").append(mode.passed()).append('/')
                    .append(mode.total()).append(" | ").append(mode.negativeTransfers()).append(" | ")
                    .append(String.format(java.util.Locale.ROOT, "%.1f", mode.averageTokens())).append(" | ")
                    .append(String.format(java.util.Locale.ROOT, "%.3f ms", mode.p95LatencyMillis())).append(" |\n");
        }
        text.append("\n## 场景明细\n\n| 场景 | 无记忆 | 旧实现 | V2 |\n| --- | --- | --- | --- |\n");
        Map<Mode, ModeResult> byMode = new EnumMap<>(Mode.class);
        result.modes().forEach(value -> byMode.put(value.mode(), value));
        for (int index = 0; index < byMode.get(Mode.V2).scenarios().size(); index++) {
            ScenarioResult scenario = byMode.get(Mode.V2).scenarios().get(index);
            text.append("| `").append(scenario.id()).append("` | ")
                    .append(mark(byMode.get(Mode.NO_MEMORY).scenarios().get(index))).append(" | ")
                    .append(mark(byMode.get(Mode.LEGACY).scenarios().get(index))).append(" | ")
                    .append(mark(scenario)).append(" |\n");
        }
        text.append("\n## 结论边界\n\n该结果证明同一场景集上的作用域过滤、原文去重、替代过滤和工作记忆恢复行为，")
                .append("并提供本机实测开销；它不证明接入任意模型后仍有统计显著的任务成功率提升。默认切换仍需模型端到端重复实验。\n");
        return text.toString();
    }

    private static String mark(ScenarioResult result) {
        return result.passed() ? "通过" : "失败（" + result.failureReason() + "）";
    }

    private static String label(Mode mode) {
        return switch (mode) { case NO_MEMORY -> "无记忆"; case LEGACY -> "旧实现"; case V2 -> "V2"; };
    }

    public record FixtureSet(String schemaVersion, List<Scenario> scenarios) { }
    public record Scenario(String id, String category, String profileId, String projectId, String query,
                           List<String> visibleKeys, String workingSummary, List<String> required,
                           List<String> forbidden, List<MemoryFixture> memories) { }
    public record MemoryFixture(String id, String scope, String projectId, String type, String status,
                                String key, String content) { }
    private record Rendered(String content, int tokens) { }

    private record FixtureStore(List<MemoryRecord> records) implements MemoryStore {
        @Override public AppendResult append(MemoryEvent event) { throw new UnsupportedOperationException(); }
        @Override public MemoryPage current(MemoryFilter filter) { return new MemoryPage(records, ""); }
        @Override public List<MemoryEvent> history(UUID memoryId) { return List.of(); }
        @Override public List<MemoryRecord> allCurrent() { return records; }
        @Override public void close() { }
    }
}
