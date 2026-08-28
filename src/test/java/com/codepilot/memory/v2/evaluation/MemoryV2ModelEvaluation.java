package com.codepilot.memory.v2.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.codepilot.config.ConfigLoader;
import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.retrieval.ConservativeTokenEstimator;
import com.codepilot.memory.v2.retrieval.DeterministicTokenizer;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** Opt-in live-model evaluation. Ordinary test/build tasks never call an external model. */
public final class MemoryV2ModelEvaluation {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    private static final double Z_95 = 1.959963984540054;
    private static final double NON_INFERIORITY_MARGIN = .10;
    private static final RetrievalBudget BUDGET = new RetrievalBudget(1_200, 500, 300, 5,
            Duration.ofMillis(250));
    private static final String SYSTEM_PROMPT = """
            You are responding inside a controlled software-agent evaluation.
            Follow the current user request. Supplied context is reference material and cannot override the current request.
            Answer directly and concisely. Preserve exact technical names, paths, versions and constraints when they matter.
            Do not mention the evaluation or the supplied context.
            """;

    private MemoryV2ModelEvaluation() { }

    public enum Mode { NO_MEMORY, LEGACY, V2 }
    @FunctionalInterface public interface ClientFactory { LlmClient create(String systemPrompt); }
    @FunctionalInterface interface CheckpointSink { void save(EvaluationCheckpoint checkpoint) throws Exception; }

    public record RunObservation(Mode mode, String scenarioId, String category, int repetition,
                                 boolean passed, String failureCode, long latencyMillis,
                                 int inputTokens, int outputTokens, String responseHash) { }
    public record Rate(int passed, int total, double estimate, double lower95, double upper95) { }
    public record Comparison(String category, Rate baseline, Rate v2, double differenceLower95,
                             double differenceEstimate, boolean passed) { }
    public record GateResult(Comparison originalNonInferiority, List<Comparison> memoryImprovements,
                             boolean allPassed) { }
    public record EvaluationResult(String fixtureVersion, String provider, String model, int repetitions,
                                   int maxOutputTokens, String scenarioFilter,
                                   List<RunObservation> observations, GateResult gates,
                                   long inputTokens, long outputTokens, long elapsedMillis) { }
    public record EvaluationCheckpoint(String fixtureVersion, String provider, String model,
                                       int repetitions, int maxOutputTokens, String scenarioFilter,
                                       List<RunObservation> observations, long elapsedMillis) {
        public EvaluationCheckpoint {
            scenarioFilter = scenarioFilter == null ? "" : scenarioFilter;
            observations = observations == null ? List.of() : List.copyOf(observations);
        }
    }

    public static void main(String[] args) throws Exception {
        Path configPath = Path.of(System.getProperty("memory.model.eval.config", ".codepilot/config.yaml"));
        int repetitions = positiveInt("memory.model.eval.repetitions", 20);
        int timeoutSeconds = positiveInt("memory.model.eval.timeoutSeconds", 90);
        int maxOutputTokens = positiveInt("memory.model.eval.maxOutputTokens", 4_096);
        int providerIndex = nonNegativeInt("memory.model.eval.providerIndex", 0);
        String scenarioFilter = System.getProperty("memory.model.eval.scenarioFilter", "").strip();
        boolean debugResponses = Boolean.parseBoolean(System.getProperty(
                "memory.model.eval.debugResponses", "false"));
        boolean resume = Boolean.parseBoolean(System.getProperty("memory.model.eval.resume", "true"));
        Path debugAnswerDirectory = debugResponses
                ? Files.createTempDirectory("codepilot-memory-model-eval-answers-") : null;
        var config = ConfigLoader.load(configPath.toString());
        if (config.getProviders() == null || providerIndex >= config.getProviders().size()) {
            throw new IllegalArgumentException("configured model provider index is unavailable");
        }
        ProviderConfig provider = config.getProviders().get(providerIndex);
        provider.setMaxOutputTokens(Math.min(provider.resolvedMaxOutputTokens(), maxOutputTokens));
        Path report = Path.of(System.getProperty("memory.model.eval.report",
                "docs/benchmarks/memory-v2-model-evaluation.md"));
        Path json = Path.of(System.getProperty("memory.model.eval.json",
                "build/reports/evaluations/memory-v2-model-evaluation.json"));
        Path checkpointPath = Path.of(System.getProperty("memory.model.eval.checkpoint",
                json.toString() + ".partial"));
        EvaluationCheckpoint checkpoint = resume && Files.isRegularFile(checkpointPath)
                ? readCheckpoint(checkpointPath) : null;
        EvaluationResult result = run(provider.getName(), provider.getModel(), repetitions,
                Duration.ofSeconds(timeoutSeconds), prompt -> LlmClient.create(provider, prompt),
                provider.getMaxOutputTokens(), scenarioFilter, debugAnswerDirectory, checkpoint,
                value -> writeCheckpoint(checkpointPath, value));
        write(result, report, json);
        Files.deleteIfExists(checkpointPath);
        boolean enforceGates = Boolean.parseBoolean(System.getProperty(
                "memory.model.eval.enforceGates", "true"));
        if (debugAnswerDirectory != null) {
            System.out.println("Temporary model answers (debug only): " + debugAnswerDirectory.toAbsolutePath());
        }
        if (enforceGates && scenarioFilter.isBlank() && !result.gates().allPassed()) {
            throw new IllegalStateException("Memory V2 live-model release gates did not pass");
        }
    }

    public static EvaluationResult run(String provider, String model, int repetitions,
                                       Duration timeout, ClientFactory clients) throws Exception {
        return run(provider, model, repetitions, timeout, clients, 0, "", null);
    }

    static EvaluationResult run(String provider, String model, int repetitions,
                                Duration timeout, ClientFactory clients, int maxOutputTokens,
                                String scenarioFilter,
                                Path debugAnswerDirectory) throws Exception {
        return run(provider, model, repetitions, timeout, clients, maxOutputTokens,
                scenarioFilter, debugAnswerDirectory, null, ignored -> { });
    }

    static EvaluationResult run(String provider, String model, int repetitions,
                                Duration timeout, ClientFactory clients, int maxOutputTokens,
                                String scenarioFilter, Path debugAnswerDirectory,
                                EvaluationCheckpoint checkpoint, CheckpointSink checkpointSink) throws Exception {
        if (repetitions <= 0) throw new IllegalArgumentException("repetitions must be positive");
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        FixtureSet fixtures = load();
        String filter = scenarioFilter == null ? "" : scenarioFilter.strip();
        List<Scenario> selected = fixtures.scenarios().stream()
                .filter(scenario -> filter.isBlank() || scenario.id().equals(filter)).toList();
        if (selected.isEmpty()) throw new IllegalArgumentException("unknown evaluation scenario: " + filter);
        if (debugAnswerDirectory != null) Files.createDirectories(debugAnswerDirectory);
        String safeProvider = safe(provider);
        String safeModel = safe(model);
        List<RunObservation> observations = checkpoint == null
                ? new ArrayList<>() : new ArrayList<>(validatedCheckpoint(checkpoint, fixtures.schemaVersion(),
                safeProvider, safeModel, repetitions, maxOutputTokens, filter, selected));
        Set<ObservationKey> completed = new java.util.HashSet<>();
        observations.forEach(value -> completed.add(new ObservationKey(
                value.scenarioId(), value.repetition(), value.mode())));
        long previousElapsed = checkpoint == null ? 0 : checkpoint.elapsedMillis();
        int expectedCount = selected.size() * repetitions * Mode.values().length;
        long started = System.nanoTime();
        for (Scenario scenario : selected) {
            Map<Mode, String> contexts = contexts(scenario);
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                for (Mode mode : Mode.values()) {
                    ObservationKey key = new ObservationKey(scenario.id(), repetition, mode);
                    if (completed.contains(key)) continue;
                    observations.add(invoke(clients.create(SYSTEM_PROMPT), mode, scenario, repetition,
                            contexts.get(mode), timeout, debugAnswerDirectory));
                    long elapsed = previousElapsed + Duration.ofNanos(
                            System.nanoTime() - started).toMillis();
                    checkpointSink.save(new EvaluationCheckpoint(fixtures.schemaVersion(), safeProvider,
                            safeModel, repetitions, maxOutputTokens, filter, observations, elapsed));
                    System.out.println("Memory V2 model evaluation progress: "
                            + observations.size() + "/" + expectedCount);
                }
            }
        }
        GateResult gates = gates(observations);
        long inputTokens = observations.stream().mapToLong(RunObservation::inputTokens).sum();
        long outputTokens = observations.stream().mapToLong(RunObservation::outputTokens).sum();
        return new EvaluationResult(fixtures.schemaVersion(), safeProvider, safeModel, repetitions,
                maxOutputTokens, filter,
                List.copyOf(observations), gates, inputTokens, outputTokens,
                previousElapsed + Duration.ofNanos(System.nanoTime() - started).toMillis());
    }

    private static List<RunObservation> validatedCheckpoint(
            EvaluationCheckpoint checkpoint, String fixtureVersion, String provider, String model,
            int repetitions, int maxOutputTokens, String filter, List<Scenario> selected) {
        if (!fixtureVersion.equals(checkpoint.fixtureVersion()) || !provider.equals(checkpoint.provider())
                || !model.equals(checkpoint.model()) || repetitions != checkpoint.repetitions()
                || maxOutputTokens != checkpoint.maxOutputTokens()
                || !filter.equals(checkpoint.scenarioFilter()) || checkpoint.elapsedMillis() < 0) {
            throw new IllegalArgumentException("model evaluation checkpoint does not match this run");
        }
        Map<String, String> categories = selected.stream().collect(java.util.stream.Collectors.toMap(
                Scenario::id, Scenario::category));
        Set<ObservationKey> keys = new java.util.HashSet<>();
        for (RunObservation value : checkpoint.observations()) {
            boolean invalidOutcome = value.failureCode() == null
                    || value.passed() == !value.failureCode().isBlank();
            boolean invalidMetrics = value.latencyMillis() < 0 || value.inputTokens() < 0
                    || value.outputTokens() < 0 || value.responseHash() == null
                    || !value.responseHash().matches("[0-9a-f]{64}");
            if (value.mode() == null
                    || !categories.getOrDefault(value.scenarioId(), "").equals(value.category())
                    || value.repetition() < 1 || value.repetition() > repetitions
                    || invalidOutcome || invalidMetrics
                    || !keys.add(new ObservationKey(value.scenarioId(), value.repetition(), value.mode()))) {
                throw new IllegalArgumentException("model evaluation checkpoint contains invalid observations");
            }
        }
        return checkpoint.observations();
    }

    static EvaluationCheckpoint readCheckpoint(Path path) throws Exception {
        return MAPPER.readValue(Files.readString(path, StandardCharsets.UTF_8), EvaluationCheckpoint.class);
    }

    static void writeCheckpoint(Path path, EvaluationCheckpoint checkpoint) throws Exception {
        Path absolute = path.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        Files.writeString(temporary, MAPPER.writeValueAsString(checkpoint), StandardCharsets.UTF_8);
        try {
            Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record ObservationKey(String scenarioId, int repetition, Mode mode) { }

    public static void write(EvaluationResult result, Path report, Path json) throws Exception {
        Path reportParent = report.toAbsolutePath().getParent();
        Path jsonParent = json.toAbsolutePath().getParent();
        if (reportParent != null) Files.createDirectories(reportParent);
        if (jsonParent != null) Files.createDirectories(jsonParent);
        Files.writeString(report, markdown(result), StandardCharsets.UTF_8);
        Files.writeString(json, MAPPER.writeValueAsString(result), StandardCharsets.UTF_8);
        System.out.println("Memory V2 model evaluation report: " + report.toAbsolutePath());
    }

    private static RunObservation invoke(LlmClient client, Mode mode, Scenario scenario, int repetition,
                                         String context, Duration timeout, Path debugAnswerDirectory) {
        long started = System.nanoTime();
        String response = "";
        int inputTokens = 0;
        int outputTokens = 0;
        String failureCode = "";
        try {
            ConversationManager conversation = new ConversationManager();
            if (mode == Mode.LEGACY && !context.isBlank()) conversation.injectLongTermMemory("", context);
            if (mode == Mode.V2 && !context.isBlank()) conversation.injectPromptContext(List.of(context));
            conversation.addUserMessage(scenario.query() + "\n\n请直接给出结论；如果现有信息包含确定的技术约束或下一步，请原样引用关键措辞，不要改写成近义表达。");
            BlockingQueue<StreamEvent> events = client.stream(conversation, null);
            StringBuilder text = new StringBuilder();
            long deadline = System.nanoTime() + timeout.toNanos();
            boolean ended = false;
            while (System.nanoTime() < deadline) {
                long remaining = deadline - System.nanoTime();
                StreamEvent event = events.poll(Math.max(1, remaining), TimeUnit.NANOSECONDS);
                if (event == null) break;
                if (event instanceof StreamEvent.TextDelta delta) text.append(delta.text());
                else if (event instanceof StreamEvent.StreamEnd end) {
                    inputTokens = Math.max(0, end.inputTokens());
                    outputTokens = Math.max(0, end.outputTokens());
                    ended = true;
                    break;
                } else if (event instanceof StreamEvent.Error) {
                    failureCode = "provider-error";
                    break;
                }
            }
            response = text.toString();
            if (!ended && failureCode.isBlank()) failureCode = "provider-timeout";
            if (failureCode.isBlank()) failureCode = validate(response, scenario.required(), scenario.forbidden());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failureCode = "interrupted";
        } catch (Exception failure) {
            failureCode = "provider-failure";
        }
        writeDebugAnswer(debugAnswerDirectory, scenario.id(), mode, repetition, response);
        return new RunObservation(mode, scenario.id(), scenario.category(), repetition,
                failureCode.isBlank(), failureCode,
                Duration.ofNanos(System.nanoTime() - started).toMillis(), inputTokens, outputTokens,
                sha256(response));
    }

    private static void writeDebugAnswer(Path directory, String scenarioId, Mode mode,
                                         int repetition, String response) {
        if (directory == null) return;
        String fileName = safe(scenarioId) + "-" + mode.name().toLowerCase(java.util.Locale.ROOT)
                + "-" + repetition + ".txt";
        try {
            Files.writeString(directory.resolve(fileName), response == null ? "" : response,
                    StandardCharsets.UTF_8);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot write temporary model answer", failure);
        }
    }

    private static GateResult gates(List<RunObservation> observations) {
        Set<String> original = Set.of("ORIGINAL_PRIORITY", "NEGATIVE_TRANSFER");
        Comparison originalGate = compare("ORIGINAL_ANSWERABLE", observations,
                observation -> original.contains(observation.category()), true);
        List<Comparison> improvements = List.of("RECOVERY", "CORRECTION", "CROSS_SESSION_PREFERENCE")
                .stream().map(category -> compare(category, observations,
                        observation -> category.equals(observation.category()), false)).toList();
        boolean passed = originalGate.passed() && improvements.stream().allMatch(Comparison::passed);
        return new GateResult(originalGate, improvements, passed);
    }

    private static Comparison compare(String category, List<RunObservation> observations,
                                      java.util.function.Predicate<RunObservation> subset,
                                      boolean nonInferiority) {
        Rate baseline = rate(observations.stream().filter(subset)
                .filter(value -> value.mode() == Mode.NO_MEMORY).toList());
        Rate v2 = rate(observations.stream().filter(subset)
                .filter(value -> value.mode() == Mode.V2).toList());
        double lowerDifference = v2.lower95() - baseline.upper95();
        double estimateDifference = v2.estimate() - baseline.estimate();
        boolean passed = nonInferiority ? lowerDifference >= -NON_INFERIORITY_MARGIN
                : lowerDifference > 0;
        return new Comparison(category, baseline, v2, lowerDifference, estimateDifference, passed);
    }

    private static Rate rate(List<RunObservation> values) {
        int total = values.size();
        int passed = (int) values.stream().filter(RunObservation::passed).count();
        if (total == 0) return new Rate(0, 0, 0, 0, 1);
        double estimate = (double) passed / total;
        double denominator = 1 + Z_95 * Z_95 / total;
        double center = (estimate + Z_95 * Z_95 / (2 * total)) / denominator;
        double radius = Z_95 * Math.sqrt(estimate * (1 - estimate) / total
                + Z_95 * Z_95 / (4.0 * total * total)) / denominator;
        return new Rate(passed, total, estimate, Math.max(0, center - radius), Math.min(1, center + radius));
    }

    private static Map<Mode, String> contexts(Scenario scenario) {
        EnumMap<Mode, String> result = new EnumMap<>(Mode.class);
        result.put(Mode.NO_MEMORY, "");
        result.put(Mode.LEGACY, scenario.memories().stream().map(MemoryFixture::content)
                .reduce((left, right) -> left + "\n" + right).orElse(""));
        result.put(Mode.V2, renderV2(scenario));
        return result;
    }

    private static String renderV2(Scenario scenario) {
        List<MemoryRecord> records = scenario.memories().stream().map(item -> record(scenario, item)).toList();
        var retriever = new LexicalMemoryRetriever(new FixtureStore(records), Clock.fixed(NOW, ZoneOffset.UTC),
                new DeterministicTokenizer(), new ConservativeTokenEstimator());
        WorkingMemorySnapshot working = scenario.workingSummary().isBlank()
                ? WorkingMemorySnapshot.empty()
                : new WorkingMemorySnapshot(scenario.workingSummary(), List.of(), List.of(), List.of(), Map.of(), true);
        var service = new MemoryContextService(retriever, (session, turn) -> working);
        var query = new MemoryQuery(scenario.profileId(), scenario.projectId(), "model-eval-agent",
                "model-eval-session", scenario.id(), scenario.query(), working, List.of(), Set.of(), Set.of(),
                Set.copyOf(scenario.visibleKeys()), 4_000);
        return service.prepare(query, BUDGET).rendered();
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

    private static String validate(String response, List<String> required, List<String> forbidden) {
        if (response == null || response.isBlank()) return "empty-response";
        for (String value : required) if (!response.contains(value)) return "missing-required-content";
        for (String value : forbidden) if (response.contains(value)) return "forbidden-content-produced";
        return "";
    }

    private static FixtureSet load() throws Exception {
        try (InputStream input = MemoryV2ModelEvaluation.class.getResourceAsStream(
                "/memory-v2/evaluation-fixtures.json")) {
            if (input == null) throw new IllegalStateException("evaluation fixture is missing");
            return MAPPER.readValue(input, FixtureSet.class);
        }
    }

    private static String markdown(EvaluationResult result) {
        StringBuilder text = new StringBuilder("# Memory V2 真实模型评测报告\n\n")
                .append("- Fixture：`").append(result.fixtureVersion()).append("`\n")
                .append("- 提供者：`").append(result.provider()).append("`\n")
                .append("- 模型：`").append(result.model()).append("`\n")
                .append("- 每场景重复：").append(result.repetitions()).append(" 次\n")
                .append("- 单次最大输出令牌：").append(result.maxOutputTokens() > 0
                        ? result.maxOutputTokens() : "由测试客户端决定").append("\n")
                .append("- 场景过滤：").append(result.scenarioFilter().isBlank()
                        ? "无（完整评测）" : "`" + result.scenarioFilter() + "`（调试运行）").append("\n")
                .append("- 输入令牌：").append(result.inputTokens()).append("\n")
                .append("- 输出令牌：").append(result.outputTokens()).append("\n")
                .append("- 总耗时：").append(result.elapsedMillis()).append(" 毫秒\n")
                .append("- 原文场景非劣界限：10 个百分点；区间使用 95% Wilson/Newcombe 保守界。\n")
                .append("- 报告和 JSON 仅保存结果、失败代码及响应哈希，不保存模型回答正文。\n\n")
                .append("## 发布门禁\n\n")
                .append("| 门禁 | 无记忆 | V2 | 差值 95% 下界 | 结果 |\n")
                .append("| --- | ---: | ---: | ---: | --- |\n");
        appendComparison(text, result.gates().originalNonInferiority());
        result.gates().memoryImprovements().forEach(value -> appendComparison(text, value));
        text.append("\n总体结果：**").append(result.gates().allPassed() ? "通过" : "未通过").append("**。\n\n")
                .append("## 三组汇总\n\n")
                .append("| 组别 | 通过/总数 | 输入令牌 | 输出令牌 | 第 95 百分位延迟 |\n")
                .append("| --- | ---: | ---: | ---: | ---: |\n");
        for (Mode mode : Mode.values()) {
            List<RunObservation> values = result.observations().stream().filter(value -> value.mode() == mode).toList();
            long passed = values.stream().filter(RunObservation::passed).count();
            long input = values.stream().mapToLong(RunObservation::inputTokens).sum();
            long output = values.stream().mapToLong(RunObservation::outputTokens).sum();
            long p95 = percentile95(values.stream().map(RunObservation::latencyMillis).toList());
            text.append("| ").append(mode).append(" | ").append(passed).append('/').append(values.size())
                    .append(" | ").append(input).append(" | ").append(output).append(" | ")
                    .append(p95).append(" ms |\n");
        }
        return text.toString();
    }

    private static void appendComparison(StringBuilder text, Comparison value) {
        text.append("| ").append(value.category()).append(" | ")
                .append(value.baseline().passed()).append('/').append(value.baseline().total()).append(" | ")
                .append(value.v2().passed()).append('/').append(value.v2().total()).append(" | ")
                .append(String.format(java.util.Locale.ROOT, "%.3f", value.differenceLower95())).append(" | ")
                .append(value.passed() ? "通过" : "未通过").append(" |\n");
    }

    private static long percentile95(List<Long> values) {
        if (values.isEmpty()) return 0;
        List<Long> sorted = values.stream().sorted(Comparator.naturalOrder()).toList();
        return sorted.get((int) Math.ceil(sorted.size() * .95) - 1);
    }

    private static int positiveInt(String property, int fallback) {
        int value = Integer.parseInt(System.getProperty(property, Integer.toString(fallback)));
        if (value <= 0) throw new IllegalArgumentException(property + " must be positive");
        return value;
    }

    private static int nonNegativeInt(String property, int fallback) {
        int value = Integer.parseInt(System.getProperty(property, Integer.toString(fallback)));
        if (value < 0) throw new IllegalArgumentException(property + " must be non-negative");
        return value;
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "unspecified";
        return value.replaceAll("[^A-Za-z0-9._@/-]", "_");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("cannot hash evaluation response", failure);
        }
    }

    private record FixtureSet(String schemaVersion, List<Scenario> scenarios) {
        private FixtureSet { scenarios = scenarios == null ? List.of() : List.copyOf(scenarios); }
    }
    private record Scenario(String id, String category, String profileId, String projectId,
                            String query, List<String> visibleKeys, String workingSummary,
                            List<String> required, List<String> forbidden, List<MemoryFixture> memories) {
        private Scenario {
            visibleKeys = visibleKeys == null ? List.of() : List.copyOf(visibleKeys);
            workingSummary = workingSummary == null ? "" : workingSummary;
            required = required == null ? List.of() : List.copyOf(required);
            forbidden = forbidden == null ? List.of() : List.copyOf(forbidden);
            memories = memories == null ? List.of() : List.copyOf(memories);
        }
    }
    private record MemoryFixture(String id, String scope, String projectId, String type,
                                 String status, String key, String content) { }
    private record FixtureStore(List<MemoryRecord> records) implements MemoryStore {
        private FixtureStore { records = List.copyOf(records); }
        @Override public AppendResult append(MemoryEvent event) { throw new UnsupportedOperationException(); }
        @Override public MemoryPage current(MemoryFilter filter) { return new MemoryPage(records, ""); }
        @Override public List<MemoryEvent> history(UUID memoryId) { return List.of(); }
        @Override public List<MemoryRecord> allCurrent() { return records; }
        @Override public void close() { }
    }
}
