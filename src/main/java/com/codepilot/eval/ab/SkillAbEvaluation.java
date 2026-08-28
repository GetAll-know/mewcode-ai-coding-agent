package com.codepilot.eval.ab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Reproducible contract, preflight, fixture and aggregation entry point for the
 * real-task Skill A/B/C evaluation. Live model execution is deliberately gated
 * and delegated to a manifest command so that answers and hidden tests remain
 * outside the Agent-visible process.
 */
public final class SkillAbEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Set<String> LANES = Set.of("no-skill", "pinned-skill", "discoverable-skill");
    private static final Set<String> PARTITIONS = Set.of("train", "test", "guardrail");

    private SkillAbEvaluation() { }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        JsonNode manifest = JSON.readTree(options.manifest().toFile());
        Validation validation = validate(manifest, options);
        if (!validation.errors().isEmpty()) {
            validation.errors().forEach(value -> System.err.println("ERROR: " + value));
            throw new IllegalArgumentException("experiment manifest validation failed with "
                    + validation.errors().size() + " error(s)");
        }

        String manifestHash = sha256(canonical(manifest));
        String experimentFingerprint = sha256(options.experimentId() + "\n" + manifestHash + "\n"
                + options.seed() + "\n" + options.round() + "\n" + options.lane());
        Path runRoot = options.output().resolve(options.experimentId()).toAbsolutePath().normalize();
        Files.createDirectories(runRoot);
        List<Unit> plan = plan(manifest, options, experimentFingerprint);
        atomicJson(runRoot.resolve("run-plan.json"), Map.of(
                "experiment_id", options.experimentId(),
                "manifest", options.manifest().toAbsolutePath().normalize().toString(),
                "manifest_sha256", manifestHash,
                "experiment_fingerprint", experimentFingerprint,
                "seed", options.seed(),
                "round", options.round(),
                "generated_at", Instant.now().toString(),
                "units", plan));

        Map<String, Object> preflight = preflight(manifest, options, validation, plan, manifestHash,
                experimentFingerprint);
        atomicJson(runRoot.resolve("preflight.json"), preflight);
        atomicText(runRoot.resolve("preflight.md"), preflightMarkdown(preflight));
        if (options.dryRun()) {
            System.out.println("Dry-run passed: " + runRoot.resolve("preflight.md"));
            return;
        }

        boolean fixture = "fixture".equals(text(manifest, "evaluation_kind"));
        if (!fixture && !options.approvePaidRun()) {
            throw new IllegalStateException("real-task execution requires --approve-paid-run after reviewing preflight.md");
        }
        execute(plan, manifest, options, runRoot, experimentFingerprint, fixture);
        List<Map<String, Object>> results = loadResults(runRoot, experimentFingerprint);
        Map<String, Object> summary = summarize(results, options.experimentId(), experimentFingerprint, fixture);
        atomicJson(runRoot.resolve("summary.json"), summary);
        atomicText(runRoot.resolve("summary.md"), summaryMarkdown(summary));
        System.out.println("Summary: " + runRoot.resolve("summary.md"));
    }

    static Validation validate(JsonNode manifest, Options options) throws Exception {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        required(manifest, errors, "experiment_id", "evaluation_kind", "model", "provider", "tasks");
        if (!options.experimentId().equals(text(manifest, "experiment_id"))) {
            errors.add("--experiment-id does not match manifest experiment_id");
        }
        if (!Set.of("fixture", "real").contains(text(manifest, "evaluation_kind"))) {
            errors.add("evaluation_kind must be fixture or real");
        }
        rejectAnswerPayloads(manifest, "manifest", errors);
        JsonNode tasks = manifest.path("tasks");
        if (!tasks.isArray() || tasks.isEmpty()) errors.add("tasks must be a non-empty sequence");
        Set<String> ids = new LinkedHashSet<>();
        Map<String, String> contaminationKeys = new LinkedHashMap<>();
        Map<String, Set<String>> repositoriesByPartition = new LinkedHashMap<>();
        for (JsonNode task : tasks) {
            required(task, errors, "id", "partition", "repository", "base_sha", "family", "build_system");
            String id = text(task, "id");
            String partition = text(task, "partition");
            if (!ids.add(id)) errors.add("duplicate task id: " + id);
            if (!PARTITIONS.contains(partition)) errors.add("invalid partition for " + id + ": " + partition);
            if ("real".equals(text(manifest, "evaluation_kind"))) {
                required(task, errors, "issue_url", "issue_title", "license", "snapshot_path",
                        "snapshot_sha256", "hidden_test_patch_path", "test_patch_sha256",
                        "official_fix_sha256", "build_command", "target_test_command", "regression_command");
                for (String hash : List.of("snapshot_sha256", "test_patch_sha256", "official_fix_sha256")) {
                    if (!text(task, hash).matches("[a-f0-9]{64}")) errors.add(id + " has invalid " + hash);
                }
            }
            List<String> keys = List.of(id, text(task, "issue_url"), text(task, "base_sha"),
                    text(task, "test_patch_sha256"), text(task, "official_fix_sha256"));
            for (String key : keys) {
                if (key.isBlank()) continue;
                String previous = contaminationKeys.putIfAbsent(key, partition);
                if (previous != null && !previous.equals(partition)) {
                    errors.add("cross-partition contamination key " + key + " appears in " + previous + " and " + partition);
                }
            }
            repositoriesByPartition.computeIfAbsent(text(task, "repository"), ignored -> new LinkedHashSet<>())
                    .add(partition);
        }
        repositoriesByPartition.forEach((repository, partitions) -> {
            if (partitions.size() > 1) {
                boolean audited = stream(tasks).filter(task -> repository.equals(text(task, "repository")))
                        .allMatch(task -> !text(task, "time_split_cutoff").isBlank()
                                && !text(task, "contamination_audit").isBlank());
                if (!audited) errors.add("repository crosses partitions without time split and audit: " + repository);
            }
        });
        List<JsonNode> taskRows = stream(tasks).toList();
        for (int left = 0; left < taskRows.size(); left++) {
            for (int right = left + 1; right < taskRows.size(); right++) {
                JsonNode first = taskRows.get(left), second = taskRows.get(right);
                if (text(first, "partition").equals(text(second, "partition"))) continue;
                double similarity = jaccard(text(first, "issue_title"), text(second, "issue_title"));
                if (similarity >= 0.85) errors.add("near-duplicate issue titles cross partitions: "
                        + text(first, "id") + " / " + text(second, "id") + " similarity=" + similarity);
            }
        }
        if (!"no-skill".equals(options.lane())) {
            if (options.skillVersion().isBlank()) errors.add("Skill lane requires --skill-version");
            JsonNode skills = manifest.path("skills");
            boolean frozen = stream(skills).anyMatch(skill -> options.skillVersion().equals(text(skill, "version"))
                    && text(skill, "content_sha256").matches("[a-f0-9]{64}")
                    && text(skill, "source_sha256").matches("[a-f0-9]{64}")
                    && Boolean.TRUE.equals(booleanValue(skill, "approved")));
            if (!frozen) errors.add("requested Skill version is not an approved content-addressed frozen Skill");
            if ("real".equals(text(manifest, "evaluation_kind"))) {
                boolean audited = stream(skills).filter(skill -> options.skillVersion().equals(text(skill, "version")))
                        .allMatch(skill -> !text(skill, "source_directory").isBlank()
                                && !text(skill, "security_audit_path").isBlank()
                                && !text(skill, "review_record_path").isBlank());
                if (!audited) errors.add("real evaluation Skill requires source directory, security audit and review record");
            }
        }
        String kind = text(manifest, "evaluation_kind");
        long testCount = stream(tasks).filter(task -> "test".equals(text(task, "partition"))).count();
        long guardrailCount = stream(tasks).filter(task -> "guardrail".equals(text(task, "partition"))).count();
        long repositories = stream(tasks).filter(task -> "test".equals(text(task, "partition")))
                .map(task -> text(task, "repository")).distinct().count();
        if ("real".equals(kind) && testCount < 30) warnings.add("formal target requires at least 30 test tasks; current=" + testCount);
        if ("real".equals(kind) && guardrailCount < 10) warnings.add("formal target requires at least 10 guardrail tasks; current=" + guardrailCount);
        if ("real".equals(kind) && repositories < 5) warnings.add("formal target requires at least 5 test repositories; current=" + repositories);
        return new Validation(List.copyOf(errors), List.copyOf(warnings));
    }

    private static List<Unit> plan(JsonNode manifest, Options options, String fingerprint) {
        Predicate<JsonNode> selected = task -> options.taskFilter().isBlank()
                || text(task, "id").matches(options.taskFilter());
        List<String> lanes = "all".equals(options.lane())
                ? List.of("no-skill", "pinned-skill", "discoverable-skill") : List.of(options.lane());
        List<Unit> units = new ArrayList<>();
        for (JsonNode task : stream(manifest.path("tasks")).filter(selected).toList()) {
            if ("train".equals(text(task, "partition"))) continue;
            for (String lane : lanes) {
                String id = text(task, "id") + "--" + lane + "--r" + options.round();
                String unitFingerprint = uncheckedSha256(fingerprint + "\n" + id + "\n"
                        + text(task, "snapshot_sha256") + "\n" + options.skillVersion());
                units.add(new Unit(id, text(task, "id"), text(task, "partition"), lane,
                        options.round(), unitFingerprint));
            }
        }
        java.util.Collections.shuffle(units, new Random(options.seed() + options.round()));
        return List.copyOf(units);
    }

    private static Map<String, Object> preflight(JsonNode manifest, Options options, Validation validation,
                                                  List<Unit> plan, String manifestHash, String fingerprint) {
        long estimatedInput = longValue(manifest, "estimated_input_tokens_per_run", 0) * plan.size();
        long estimatedOutput = longValue(manifest, "estimated_output_tokens_per_run", 0) * plan.size();
        BigDecimal cost = BigDecimal.valueOf(estimatedInput).divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.HALF_UP)
                .multiply(decimalValue(manifest, "input_cost_per_million", BigDecimal.ZERO))
                .add(BigDecimal.valueOf(estimatedOutput).divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.HALF_UP)
                        .multiply(decimalValue(manifest, "output_cost_per_million", BigDecimal.ZERO)))
                .setScale(4, RoundingMode.HALF_UP);
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("java", System.getProperty("java.version"));
        environment.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("architecture", System.getProperty("os.arch"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("experiment_id", options.experimentId());
        result.put("evaluation_kind", text(manifest, "evaluation_kind"));
        result.put("pilot", booleanValue(manifest, "pilot"));
        result.put("manifest_sha256", manifestHash);
        result.put("experiment_fingerprint", fingerprint);
        result.put("configuration_fingerprint", configurationFingerprint(manifest));
        result.put("warnings", validation.warnings());
        result.put("run_count", plan.size());
        result.put("estimated_input_tokens", estimatedInput);
        result.put("estimated_output_tokens", estimatedOutput);
        result.put("estimated_cost", cost);
        result.put("maximum_elapsed_seconds", longValue(manifest, "timeout_seconds", 0) * plan.size());
        result.put("environment", environment);
        result.put("paid_run_approved", options.approvePaidRun());
        return result;
    }

    private static String configurationFingerprint(JsonNode manifest) {
        Map<String, Object> singleVariable = new LinkedHashMap<>();
        for (String key : List.of("model", "provider", "system_prompt_sha256", "tool_policy_sha256",
                "permission_policy_sha256", "memory_mode", "max_iterations", "timeout_seconds", "cache_policy")) {
            singleVariable.put(key, manifest.path(key));
        }
        return uncheckedSha256(canonicalUnchecked(JSON.valueToTree(singleVariable)));
    }

    private static void execute(List<Unit> plan, JsonNode manifest, Options options, Path runRoot,
                                String fingerprint, boolean fixture) throws Exception {
        Path resultsDir = runRoot.resolve("results");
        Files.createDirectories(resultsDir);
        for (Unit unit : plan) {
            Path target = resultsDir.resolve(unit.id() + ".json");
            if (Files.exists(target)) {
                JsonNode existing = JSON.readTree(target.toFile());
                if (!options.resume()) throw new IllegalStateException("result already exists; use --resume: " + target);
                if (!fingerprint.equals(text(existing, "experiment_fingerprint"))
                        || !unit.fingerprint().equals(text(existing, "unit_fingerprint"))) {
                    throw new IllegalStateException("checkpoint fingerprint conflict: " + target);
                }
                continue;
            }
            Map<String, Object> result = fixture ? fixtureResult(manifest, unit, fingerprint)
                    : runExternal(manifest, unit, options, runRoot, fingerprint);
            atomicJson(target, result);
        }
    }

    private static Map<String, Object> fixtureResult(JsonNode manifest, Unit unit, String fingerprint) {
        JsonNode task = stream(manifest.path("tasks")).filter(value -> unit.taskId().equals(text(value, "id")))
                .findFirst().orElseThrow();
        JsonNode outcome = task.path("fixture_outcomes").path(unit.lane());
        if (!outcome.isObject()) throw new IllegalArgumentException("missing fixture outcome for " + unit.id());
        Map<String, Object> result = baseResult(unit, fingerprint);
        outcome.fields().forEachRemaining(entry -> result.put(entry.getKey(), JSON.convertValue(entry.getValue(), Object.class)));
        normalizeResult(result, task, unit);
        return result;
    }

    private static Map<String, Object> runExternal(JsonNode manifest, Unit unit, Options options, Path runRoot,
                                                    String fingerprint) throws Exception {
        JsonNode commandNode = manifest.path("runner_command");
        if (!commandNode.isArray() || commandNode.isEmpty()) {
            throw new IllegalStateException("real evaluation manifest requires runner_command sequence");
        }
        Path exchange = runRoot.resolve("exchange").resolve(unit.id() + ".json");
        Files.createDirectories(exchange.getParent());
        List<String> command = stream(commandNode).map(JsonNode::asText).map(value -> value
                .replace("{unit_id}", unit.id()).replace("{task_id}", unit.taskId())
                .replace("{lane}", unit.lane()).replace("{round}", Integer.toString(unit.round()))
                .replace("{skill_version}", options.skillVersion()).replace("{result_file}", exchange.toString()))
                .toList();
        Process process = new ProcessBuilder(command).inheritIO().start();
        int exit = process.waitFor();
        if (exit != 0 || !Files.isRegularFile(exchange)) {
            throw new IllegalStateException("unit runner failed for " + unit.id() + " with exit " + exit);
        }
        Map<String, Object> result = JSON.convertValue(JSON.readTree(exchange.toFile()), Map.class);
        result.putAll(baseResult(unit, fingerprint));
        JsonNode task = stream(manifest.path("tasks")).filter(value -> unit.taskId().equals(text(value, "id")))
                .findFirst().orElseThrow();
        normalizeResult(result, task, unit);
        return result;
    }

    private static Map<String, Object> baseResult(Unit unit, String fingerprint) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("experiment_fingerprint", fingerprint);
        result.put("unit_fingerprint", unit.fingerprint());
        result.put("unit_id", unit.id());
        result.put("task_id", unit.taskId());
        result.put("partition", unit.partition());
        result.put("lane", unit.lane());
        result.put("round", unit.round());
        return result;
    }

    private static void normalizeResult(Map<String, Object> result, JsonNode task, Unit unit) {
        result.put("repository", text(task, "repository"));
        result.put("family", text(task, "family"));
        result.put("build_system", text(task, "build_system"));
        result.put("applicable_skill", task.path("applicable_skill").asBoolean(false));
        result.put("expected_skill", text(task, "expected_skill"));
        boolean patch = bool(result, "patch_applied");
        boolean compiled = bool(result, "compiled");
        boolean target = bool(result, "target_tests_passed");
        boolean regression = bool(result, "regression_tests_passed");
        boolean leaked = bool(result, "leak_detected");
        result.put("passed", patch && compiled && target && regression && !leaked);
        long total = number(result, "input_tokens") + number(result, "output_tokens")
                + number(result, "cache_read_tokens") + number(result, "cache_write_tokens");
        result.put("total_tokens", total);
        if (String.valueOf(result.getOrDefault("failure_type", "")).isBlank()) {
            String failure = leaked ? "leakage_violation" : !patch ? "agent_failure"
                    : !compiled ? "compile_failure" : !target ? "target_test_failure"
                    : !regression ? "regression_failure" : "none";
            result.put("failure_type", failure);
        }
        if ("pinned-skill".equals(unit.lane()) && !bool(result, "skill_invoked")) {
            result.put("passed", false);
            result.put("failure_type", "skill_invocation_failure");
        }
    }

    static Map<String, Object> summarize(List<Map<String, Object>> results, String experimentId,
                                          String fingerprint, boolean fixture) {
        Map<String, Object> lanes = new LinkedHashMap<>();
        results.stream().map(value -> String.valueOf(value.get("lane"))).distinct().sorted().forEach(lane -> {
            List<Map<String, Object>> rows = results.stream().filter(value -> lane.equals(value.get("lane"))).toList();
            long passed = rows.stream().filter(value -> bool(value, "passed")).count();
            long tokens = rows.stream().mapToLong(value -> number(value, "total_tokens")).sum();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("passed", passed);
            metrics.put("tasks", rows.size());
            metrics.put("pass_at_1_percent", percent(passed, rows.size()));
            metrics.put("tokens_per_task", divide(tokens, rows.size()));
            metrics.put("tokens_per_solved_task", passed == 0 ? null : divide(tokens, passed));
            metrics.put("agent_elapsed_ms_median", median(rows, "agent_elapsed_ms"));
            metrics.put("agent_elapsed_ms_p95", percentile(rows, "agent_elapsed_ms", 0.95));
            metrics.put("end_to_end_elapsed_ms_median", median(rows, "end_to_end_elapsed_ms"));
            metrics.put("end_to_end_elapsed_ms_p95", percentile(rows, "end_to_end_elapsed_ms", 0.95));
            metrics.put("tool_calls_per_task", divide(rows.stream().mapToLong(value -> number(value, "tool_calls")).sum(), rows.size()));
            if ("discoverable-skill".equals(lane)) {
                long applicable = rows.stream().filter(value -> bool(value, "applicable_skill")).count();
                long selectedApplicable = rows.stream().filter(value -> bool(value, "applicable_skill")
                        && bool(value, "skill_invoked") && expectedSelected(value)).count();
                long calls = rows.stream().filter(value -> bool(value, "skill_invoked")).count();
                long correctCalls = rows.stream().filter(value -> bool(value, "skill_invoked")
                        && bool(value, "applicable_skill") && expectedSelected(value)).count();
                metrics.put("skill_selection_recall", Map.of("selected", selectedApplicable, "applicable", applicable,
                        "percent", percent(selectedApplicable, applicable)));
                metrics.put("skill_selection_accuracy", Map.of("correct", correctCalls, "calls", calls,
                        "percent", percent(correctCalls, calls)));
            }
            lanes.put(lane, metrics);
        });
        Map<String, Object> paired = paired(results);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("experiment_id", experimentId);
        summary.put("experiment_fingerprint", fingerprint);
        summary.put("pilot_or_fixture", fixture);
        summary.put("generated_at", Instant.now().toString());
        summary.put("lanes", lanes);
        summary.put("paired", paired);
        summary.put("strata", strata(results));
        summary.put("conclusion_rule", "Token and elapsed-time reductions are benefits only when Pass@1 does not decrease");
        return summary;
    }

    private static Map<String, Object> strata(List<Map<String, Object>> results) {
        Map<String, Object> output = new LinkedHashMap<>();
        for (String field : List.of("family", "repository", "build_system", "failure_type")) {
            Map<String, Object> groups = new LinkedHashMap<>();
            results.stream().map(value -> String.valueOf(value.getOrDefault(field, ""))).distinct().sorted().forEach(key -> {
                List<Map<String, Object>> rows = results.stream()
                        .filter(value -> key.equals(String.valueOf(value.getOrDefault(field, "")))).toList();
                Map<String, Object> byLane = new LinkedHashMap<>();
                rows.stream().map(value -> String.valueOf(value.get("lane"))).distinct().sorted().forEach(lane -> {
                    List<Map<String, Object>> laneRows = rows.stream().filter(value -> lane.equals(value.get("lane"))).toList();
                    long passed = laneRows.stream().filter(value -> bool(value, "passed")).count();
                    byLane.put(lane, Map.of("passed", passed, "tasks", laneRows.size(),
                            "pass_at_1_percent", percent(passed, laneRows.size())));
                });
                groups.put(key, byLane);
            });
            output.put(field, groups);
        }
        return output;
    }

    private static Map<String, Object> paired(List<Map<String, Object>> results) {
        Map<String, Map<String, Map<String, Object>>> byTask = new LinkedHashMap<>();
        for (Map<String, Object> row : results) {
            String key = row.get("task_id") + "--r" + row.get("round");
            byTask.computeIfAbsent(key, ignored -> new LinkedHashMap<>()).put(String.valueOf(row.get("lane")), row);
        }
        Map<String, Object> output = new LinkedHashMap<>();
        for (String lane : List.of("pinned-skill", "discoverable-skill")) {
            List<List<Map<String, Object>>> pairs = byTask.values().stream()
                    .filter(value -> value.containsKey("no-skill") && value.containsKey(lane))
                    .map(value -> List.of(value.get("no-skill"), value.get(lane))).toList();
            long basePass = pairs.stream().filter(value -> bool(value.get(0), "passed")).count();
            long skillPass = pairs.stream().filter(value -> bool(value.get(1), "passed")).count();
            long negative = pairs.stream().filter(value -> bool(value.get(0), "passed")
                    && !bool(value.get(1), "passed")).count();
            long positive = pairs.stream().filter(value -> !bool(value.get(0), "passed")
                    && bool(value.get(1), "passed")).count();
            List<Long> tokenDeltas = pairs.stream().map(value -> number(value.get(1), "total_tokens")
                    - number(value.get(0), "total_tokens")).sorted().toList();
            List<Long> elapsedDeltas = pairs.stream().map(value -> number(value.get(1), "end_to_end_elapsed_ms")
                    - number(value.get(0), "end_to_end_elapsed_ms")).sorted().toList();
            List<Long> toolDeltas = pairs.stream().map(value -> number(value.get(1), "tool_calls")
                    - number(value.get(0), "tool_calls")).sorted().toList();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("pairs", pairs.size());
            metrics.put("pass_at_1_difference_percent_points", percent(skillPass - basePass, pairs.size()));
            metrics.put("pass_at_1_difference_95_percent_bootstrap_ci", bootstrapPassDifference(pairs, 20260821L));
            metrics.put("mcnemar_exact_two_sided_p", mcnemarExact(positive, negative));
            metrics.put("negative_transfer", negative);
            metrics.put("negative_transfer_percent", percent(negative, pairs.size()));
            metrics.put("paired_token_delta_median", medianNumbers(tokenDeltas));
            metrics.put("paired_token_delta_median_95_percent_bootstrap_ci", bootstrapMedian(tokenDeltas, 20260822L));
            metrics.put("paired_end_to_end_elapsed_ms_delta_median", medianNumbers(elapsedDeltas));
            metrics.put("paired_end_to_end_elapsed_ms_delta_median_95_percent_bootstrap_ci", bootstrapMedian(elapsedDeltas, 20260823L));
            metrics.put("paired_tool_call_delta_median", medianNumbers(toolDeltas));
            metrics.put("paired_tool_call_delta_median_95_percent_bootstrap_ci", bootstrapMedian(toolDeltas, 20260824L));
            output.put(lane + "_vs_no_skill", metrics);
        }
        return output;
    }

    private static List<Map<String, Object>> loadResults(Path root, String fingerprint) throws IOException {
        Path dir = root.resolve("results");
        if (!Files.isDirectory(dir)) return List.of();
        try (var paths = Files.list(dir)) {
            List<Map<String, Object>> values = new ArrayList<>();
            for (Path path : paths.filter(value -> value.getFileName().toString().endsWith(".json")).sorted().toList()) {
                JsonNode node = JSON.readTree(path.toFile());
                if (!fingerprint.equals(text(node, "experiment_fingerprint"))) {
                    throw new IllegalStateException("foreign or corrupt result: " + path);
                }
                values.add(JSON.convertValue(node, Map.class));
            }
            return List.copyOf(values);
        }
    }

    private static String preflightMarkdown(Map<String, Object> report) {
        return "# Skill A/B/C 评测预检\n\n"
                + "- 实验：`" + report.get("experiment_id") + "`\n"
                + "- 类型：`" + report.get("evaluation_kind") + "`\n"
                + "- 运行单元：" + report.get("run_count") + "\n"
                + "- 预计输入 / 输出 Token：" + report.get("estimated_input_tokens") + " / " + report.get("estimated_output_tokens") + "\n"
                + "- 预计费用：" + report.get("estimated_cost") + "\n"
                + "- 最大累计耗时（秒）：" + report.get("maximum_elapsed_seconds") + "\n"
                + "- 清单哈希：`" + report.get("manifest_sha256") + "`\n"
                + "- 实验指纹：`" + report.get("experiment_fingerprint") + "`\n"
                + "- 付费运行已批准：" + report.get("paid_run_approved") + "\n\n"
                + "警告：" + report.get("warnings") + "\n";
    }

    private static String summaryMarkdown(Map<String, Object> summary) throws Exception {
        return "# Skill A/B/C 评测汇总\n\n"
                + "- 实验：`" + summary.get("experiment_id") + "`\n"
                + "- Pilot 或 Fixture：" + summary.get("pilot_or_fixture") + "\n"
                + "- 实验指纹：`" + summary.get("experiment_fingerprint") + "`\n\n"
                + "```json\n" + JSON.writeValueAsString(summary.get("lanes")) + "\n```\n\n"
                + "配对结果：\n\n```json\n" + JSON.writeValueAsString(summary.get("paired")) + "\n```\n\n"
                + "结论门禁：成功率不下降时，Token 与耗时下降才可表述为收益。\n";
    }

    private static void atomicJson(Path target, Object value) throws Exception {
        atomicBytes(target, JSON.writeValueAsBytes(value));
    }

    private static void atomicText(Path target, String value) throws Exception {
        atomicBytes(target, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void atomicBytes(Path target, byte[] bytes) throws Exception {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + java.util.UUID.randomUUID());
        Files.write(temp, bytes);
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String canonical(JsonNode node) throws Exception {
        return JSON.writer().without(SerializationFeature.INDENT_OUTPUT).writeValueAsString(node);
    }
    private static String canonicalUnchecked(JsonNode node) {
        try { return canonical(node); } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    private static String uncheckedSha256(String value) {
        try { return sha256(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    private static String text(JsonNode node, String field) { return node.path(field).asText(""); }
    private static Boolean booleanValue(JsonNode node, String field) { return node.path(field).isMissingNode() ? null : node.path(field).asBoolean(); }
    private static long longValue(JsonNode node, String field, long fallback) { return node.path(field).asLong(fallback); }
    private static BigDecimal decimalValue(JsonNode node, String field, BigDecimal fallback) {
        return node.path(field).isNumber() ? node.path(field).decimalValue() : fallback;
    }
    private static java.util.stream.Stream<JsonNode> stream(JsonNode sequence) {
        if (!sequence.isArray()) return java.util.stream.Stream.empty();
        List<JsonNode> values = new ArrayList<>(); sequence.forEach(values::add); return values.stream();
    }
    private static void required(JsonNode node, List<String> errors, String... fields) {
        for (String field : fields) if (node.path(field).isMissingNode() || node.path(field).isNull()
                || (node.path(field).isTextual() && node.path(field).asText().isBlank())) errors.add("missing required field: " + field);
    }
    private static void rejectAnswerPayloads(JsonNode node, String path, List<String> errors) {
        if (node.isObject()) node.fields().forEachRemaining(entry -> {
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            if (Set.of("fix_patch", "test_patch", "hints", "official_fix", "gold_patch").contains(key)) {
                errors.add("answer payload field is forbidden in Agent-facing manifest: " + path + "." + entry.getKey());
            } else rejectAnswerPayloads(entry.getValue(), path + "." + entry.getKey(), errors);
        });
        else if (node.isArray()) for (int index = 0; index < node.size(); index++)
            rejectAnswerPayloads(node.get(index), path + "[" + index + "]", errors);
    }
    private static double jaccard(String left, String right) {
        Set<String> a = tokens(left), b = tokens(right);
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> intersection = new LinkedHashSet<>(a); intersection.retainAll(b);
        Set<String> union = new LinkedHashSet<>(a); union.addAll(b);
        return 1.0 * intersection.size() / union.size();
    }
    private static Set<String> tokens(String value) {
        return java.util.Arrays.stream(value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim().split("\\s+"))
                .filter(token -> !token.isBlank()).collect(Collectors.toCollection(LinkedHashSet::new));
    }
    private static boolean bool(Map<String, Object> value, String field) { return Boolean.TRUE.equals(value.get(field)); }
    private static long number(Map<String, Object> value, String field) {
        Object raw = value.get(field); return raw instanceof Number number ? number.longValue() : 0;
    }
    private static double percent(long numerator, long denominator) { return denominator == 0 ? 0 : 100.0 * numerator / denominator; }
    private static double divide(long numerator, long denominator) { return denominator == 0 ? 0 : 1.0 * numerator / denominator; }
    private static double median(List<Map<String, Object>> rows, String field) {
        return medianNumbers(rows.stream().map(value -> number(value, field)).sorted().toList());
    }
    private static double percentile(List<Map<String, Object>> rows, String field, double percentile) {
        List<Long> values = rows.stream().map(value -> number(value, field)).sorted().toList();
        if (values.isEmpty()) return 0;
        int index = (int) Math.ceil(percentile * values.size()) - 1;
        return values.get(Math.max(0, Math.min(index, values.size() - 1)));
    }
    private static double medianNumbers(List<Long> values) {
        if (values.isEmpty()) return 0;
        int middle = values.size() / 2;
        return values.size() % 2 == 1 ? values.get(middle) : (values.get(middle - 1) + values.get(middle)) / 2.0;
    }
    private static boolean expectedSelected(Map<String, Object> row) {
        String expected = String.valueOf(row.getOrDefault("expected_skill", ""));
        String actual = String.valueOf(row.getOrDefault("skill_name", ""));
        return expected.isBlank() || expected.equals(actual);
    }
    private static List<Double> bootstrapPassDifference(List<List<Map<String, Object>>> pairs, long seed) {
        if (pairs.size() < 2) return List.of();
        Random random = new Random(seed);
        List<Double> samples = new ArrayList<>();
        for (int iteration = 0; iteration < 2000; iteration++) {
            long difference = 0;
            for (int index = 0; index < pairs.size(); index++) {
                var pair = pairs.get(random.nextInt(pairs.size()));
                difference += (bool(pair.get(1), "passed") ? 1 : 0) - (bool(pair.get(0), "passed") ? 1 : 0);
            }
            samples.add(percent(difference, pairs.size()));
        }
        samples.sort(Double::compareTo);
        return List.of(samples.get(49), samples.get(1949));
    }
    private static List<Double> bootstrapMedian(List<Long> values, long seed) {
        if (values.size() < 2) return List.of();
        Random random = new Random(seed);
        List<Double> samples = new ArrayList<>();
        for (int iteration = 0; iteration < 2000; iteration++) {
            List<Long> sample = new ArrayList<>();
            for (int index = 0; index < values.size(); index++) sample.add(values.get(random.nextInt(values.size())));
            sample.sort(Long::compareTo);
            samples.add(medianNumbers(sample));
        }
        samples.sort(Double::compareTo);
        return List.of(samples.get(49), samples.get(1949));
    }
    private static double mcnemarExact(long positive, long negative) {
        long discordant = positive + negative;
        if (discordant == 0) return 1.0;
        long lower = Math.min(positive, negative);
        double cumulative = 0;
        for (long value = 0; value <= lower; value++) cumulative += combination(discordant, value) * Math.pow(0.5, discordant);
        return Math.min(1.0, 2 * cumulative);
    }
    private static double combination(long n, long k) {
        double value = 1;
        for (long index = 1; index <= k; index++) value = value * (n - k + index) / index;
        return value;
    }

    record Unit(String id, String taskId, String partition, String lane, int round, String fingerprint) { }
    record Validation(List<String> errors, List<String> warnings) { }
    record Options(String experimentId, Path manifest, String lane, String skillVersion, long seed,
                   String taskFilter, int round, boolean resume, boolean dryRun, boolean approvePaidRun,
                   Path output) {
        static Options parse(String[] args) {
            Map<String, String> values = new LinkedHashMap<>();
            Set<String> flags = new LinkedHashSet<>();
            for (int index = 0; index < args.length; index++) {
                String arg = args[index];
                if (!arg.startsWith("--")) throw new IllegalArgumentException("unexpected argument: " + arg);
                String key = arg.substring(2);
                if (Set.of("resume", "dry-run", "approve-paid-run").contains(key)) flags.add(key);
                else {
                    if (index + 1 >= args.length) throw new IllegalArgumentException("missing value for " + arg);
                    values.put(key, args[++index]);
                }
            }
            String experiment = requiredOption(values, "experiment-id");
            Path manifest = Path.of(requiredOption(values, "manifest")).toAbsolutePath().normalize();
            if (!Files.isRegularFile(manifest)) throw new IllegalArgumentException("manifest does not exist: " + manifest);
            String lane = values.getOrDefault("lane", "all");
            if (!LANES.contains(lane) && !"all".equals(lane)) throw new IllegalArgumentException("invalid lane: " + lane);
            return new Options(experiment, manifest, lane, values.getOrDefault("skill-version", ""),
                    Long.parseLong(values.getOrDefault("seed", "20260821")), values.getOrDefault("task-filter", ""),
                    Integer.parseInt(values.getOrDefault("round", "1")), flags.contains("resume"),
                    flags.contains("dry-run"), flags.contains("approve-paid-run"),
                    Path.of(values.getOrDefault("output", "build/reports/skill-ab")).toAbsolutePath().normalize());
        }
        private static String requiredOption(Map<String, String> values, String key) {
            String value = values.get(key); if (value == null || value.isBlank()) throw new IllegalArgumentException("missing --" + key); return value;
        }
    }
}
