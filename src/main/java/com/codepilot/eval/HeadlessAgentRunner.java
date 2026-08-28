package com.codepilot.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.codepilot.agent.Agent;
import com.codepilot.agent.AgentEvent;
import com.codepilot.config.ConfigLoader;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.permission.PermissionMode;
import com.codepilot.permission.PermissionResponse;
import com.codepilot.prompt.PromptBuilder;
import com.codepilot.tool.FileStateCache;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import com.codepilot.tool.impl.EditFileTool;
import com.codepilot.tool.impl.ReadFileTool;
import com.codepilot.tool.impl.ToolSearchTool;
import com.codepilot.tool.impl.WriteFileTool;
import com.codepilot.runtime.spi.SkillExecutionService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class HeadlessAgentRunner {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final ObjectMapper COMPACT_MAPPER = new ObjectMapper();

    private HeadlessAgentRunner() {}

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseArgs(args);
        Path configPath = requiredPath(options, "config");
        Path promptPath = requiredPath(options, "prompt-file");
        Path resultPath = requiredPath(options, "result-file");
        Path tracePath = optionalPath(options, "trace-file");
        int timeoutSeconds = Integer.parseInt(options.getOrDefault("timeout-seconds", "600"));
        int maxIterations = Integer.parseInt(options.getOrDefault("max-iterations", "20"));
        String schemaMode = options.getOrDefault("schema-mode", "on-demand");
        int deferredToolCount = Integer.parseInt(options.getOrDefault("deferred-tool-count", "0"));
        String lane = options.getOrDefault("lane", "no-skill");
        String architectureLane = options.getOrDefault("architecture-lane", "sequential");
        System.setProperty("codepilot.team.evaluation", "team".equals(architectureLane) ? "true" : "false");
        System.setProperty("codepilot.team.reportsReady", "false");
        String skillName = options.getOrDefault("skill-name", "");
        String skillVersion = options.getOrDefault("skill-version", "");
        if (!schemaMode.equals("on-demand") && !schemaMode.equals("eager")) {
            throw new IllegalArgumentException("--schema-mode must be on-demand or eager");
        }
        if (!Set.of("no-skill", "pinned-skill", "discoverable-skill").contains(lane)) {
            throw new IllegalArgumentException("--lane must be no-skill, pinned-skill or discoverable-skill");
        }
        if (!Set.of("sequential", "team").contains(architectureLane)) {
            throw new IllegalArgumentException("--architecture-lane must be sequential or team");
        }
        if ("pinned-skill".equals(lane) && (skillName.isBlank() || skillVersion.isBlank())) {
            throw new IllegalArgumentException("pinned-skill requires --skill-name and --skill-version");
        }

        var appConfig = ConfigLoader.load(configPath.toString());
        if (appConfig.getProviders() == null || appConfig.getProviders().isEmpty()) {
            throw new IllegalArgumentException("No provider configured");
        }

        var provider = appConfig.getProviders().get(0);
        String workDir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize().toString();
        String prompt = Files.readString(promptPath, StandardCharsets.UTF_8);
        var environment = PromptBuilder.detectEnvironment(provider.getModel());
        String systemPrompt = PromptBuilder.buildSystemPrompt(
                environment, new PromptBuilder.BuildOptions(null));

        String sessionId = "eval-" + java.util.UUID.randomUUID();
        int exitCode;
        var teamManager = new com.codepilot.teams.TeamManager();
        var request = new com.codepilot.runtime.RuntimeBootstrap.ProfileRequest(
                Path.of(workDir), sessionId, provider, systemPrompt,
                appConfig.getMcpServers(), appConfig.getHooks(), teamManager,
                ignored -> { }, com.codepilot.evolution.SkillEvolutionConfig.defaults(), Map.of(),
                "headless-evaluation", null, "evaluation", PermissionMode.BYPASS);
        try (var runtime = com.codepilot.runtime.RuntimeBootstrap.startProfile(request)) {
        var recorder = runtime.openSession(sessionId, false);
        recorder.sessionStarted(new com.codepilot.session.event.SessionHeader(
                1, workDir, System.currentTimeMillis(), "", null, false, "evaluation"));
        Agent agent = runtime.createAgent(sessionId);
        // Long public Java builds routinely exceed the generic 120-second tool
        // budget. Keep the same policy for sequential and Team lanes, while
        // allowing Bash's explicit per-call limit (up to 600s) to take effect.
        agent.setToolExecutionPolicy(new com.codepilot.agent.ToolExecutionPolicy(
                com.codepilot.agent.ToolExecutionPolicy.DEFAULT_MAX_READ_CONCURRENCY,
                com.codepilot.agent.ToolExecutionPolicy.DEFAULT_TOOL_TIMEOUT,
                Map.of("Bash", Duration.ofSeconds(600))));
        if ("team".equals(architectureLane)) {
            // Teammates deliver findings through the file mailbox. The lead
            // must drain it at the start of every iteration or it will wait
            // until the iteration limit without ever seeing their reports.
            agent.setNotificationFn(() -> com.codepilot.teams.TeammateRunner.drainLeadMailbox(teamManager));
        }
        if ("sequential".equals(architectureLane)) {
            Set<String> coordinationTools = Set.of("Agent", "TeamCreate", "TeamDelete", "SendMessage", "TaskClaim");
            agent.setToolNameFilter(name -> !coordinationTools.contains(name));
        }
        ToolRegistry registry = agent.getRegistry();
        SkillExecutionService skillExecution = runtime.skillExecution();
        var availableSkills = skillExecution.list();
        AtomicBoolean skillSelected = new AtomicBoolean(false);
        AtomicBoolean skillInvoked = new AtomicBoolean(false);
        AtomicReference<String> actualSkillName = new AtomicReference<>("");
        AtomicReference<String> actualSkillVersion = new AtomicReference<>("");
        if ("pinned-skill".equals(lane)) {
            var pinned = availableSkills.stream().filter(value -> value.name().equals(skillName))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("pinned Skill is not installed: " + skillName));
            if (!skillVersion.equals(pinned.version())) {
                throw new IllegalArgumentException("pinned Skill version mismatch: expected=" + skillVersion
                        + " actual=" + pinned.version());
            }
            skillSelected.set(true);
            var execution = skillExecution.execute(skillName, prompt, sessionId, agent, null);
            if (execution.forked()) throw new IllegalArgumentException("pinned evaluation currently requires an inline Skill");
            skillInvoked.set(true);
            actualSkillName.set(skillName);
            actualSkillVersion.set(pinned.version());
        } else if ("discoverable-skill".equals(lane)) {
            registry.register(discoverableSkillTool(skillExecution, availableSkills, sessionId, agent,
                    skillSelected, skillInvoked, actualSkillName, actualSkillVersion));
            String catalog = availableSkills.stream().map(value -> "- " + value.name() + " [" + value.version()
                    + "]: " + value.description()).collect(java.util.stream.Collectors.joining("\n"));
            agent.setSystemPrompt(systemPrompt + "\n\n## Available Skills\n\n"
                    + (catalog.isBlank() ? "No experimental Skills are available." : catalog)
                    + "\nUse the UseSkill tool only when a listed Skill is relevant.\n");
        }
        registerDeferredBenchmarkTools(registry, deferredToolCount);
        if (schemaMode.equals("eager")) {
            for (String toolName : registry.getDeferredToolNames()) {
                registry.markDiscovered(toolName);
            }
        }
        if (registry.get("ToolSearch") == null) {
            registry.register(new ToolSearchTool(registry, provider.getProtocol()));
        }
        configureFileStateCache(registry);
        int initialSchemaChars = COMPACT_MAPPER.writeValueAsString(
                registry.getAllSchemas(provider.getProtocol())).length();

        agent.setWorkDir(workDir);
        agent.setMaxIterations(maxIterations);
        String architectureInstruction = "team".equals(architectureLane)
                ? "Use TeamCreate and at most two Agent teammates with non-overlapping implementation roles. Teammates must directly edit their assigned production/test files, run a focused check when practical, and report exact changed paths; do not use research-only teammates for this coding lane. After their first reports arrive, stop spawning, inspect the shared diff, integrate the edits, run focused tests, and finish; do not wait indefinitely for idle teammates. HARD EVALUATION GATE: when a team-notification says all spawned teammates have delivered their initial reports, immediately enter final integration mode. In final integration mode, do not call TeamCreate, Agent, SendMessage, Glob, or broad repository searches; inspect git diff/status and the actual changed paths reported by each teammate, reconcile missing edits before building, run the narrow compile/test command once, fix one targeted failure if needed, then stop. A report claiming completion without corresponding shared-worktree paths is a blocker to resolve, not a reason to start broad discovery."
                : "Complete the work yourself. Sub-agents, teams, forks, and teammate delegation are disabled for this control lane.";
        agent.setInstructions("""
                You are running inside an automated coding evaluation. Work autonomously in the current repository.
                Inspect the existing code, implement the requested change, and run the visible tests when possible.
                Do not merely describe a solution. Modify the repository so the requested behavior is implemented.
                The process already starts at the repository root. Use relative paths and do not cd to an absolute Windows path.
                After locating the relevant implementation, make a focused change; avoid repeating equivalent searches.
                Do not ask the user questions. Do not access paths outside the current repository.
                """ + "\n" + architectureInstruction);

        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage(prompt);

        Instant startedAt = Instant.now();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        java.util.concurrent.BlockingQueue<AgentEvent> queue = agent.run(conversation);
        List<Map<String, Object>> trace = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Set<String> toolCallIds = new HashSet<>();
        int toolErrors = 0;
        int turns = 0;
        int inputTokens = 0;
        int outputTokens = 0;
        boolean timedOut = false;
        boolean completed = false;
        int teamGateResumes = 0;
        String pendingValidationToolId = null;

        while (System.nanoTime() < deadline) {
            // In the evaluation lane, teammate work is already in the shared
            // worktree. Stop the Lead's coordination loop once every teammate
            // has reported and real source/test changes exist; the harness then
            // owns the independent compile/test quality gate. This prevents
            // post-report mailbox polling and repeated exploratory builds from
            // dominating Team end-to-end latency.
            AgentEvent event = queue.poll(1, TimeUnit.SECONDS);
            if (event == null) continue;
            trace.add(traceEvent(event));

            // Team integration is complete once the Lead has reviewed real
            // shared changes and handed off the first Gradle validation. The
            // harness owns the compile/test gate; do not charge a second,
            // potentially interactive Gradle process to LLM coordination.
            if (event instanceof AgentEvent.ToolUseEvent toolUse
                    && "team".equals(architectureLane)
                    && !teamManager.hasIncompleteTeams()
                    && hasSharedWorktreeChanges(workDir)
                    && isGradleValidation(toolUse.args())) {
                pendingValidationToolId = toolUse.toolId();
            }

            switch (event) {
                case AgentEvent.ToolUseEvent toolUse -> toolCallIds.add(toolUse.toolId());
                case AgentEvent.ToolResultEvent toolResult -> {
                    if (toolResult.isError()) toolErrors++;
                    if (pendingValidationToolId != null && pendingValidationToolId.equals(toolResult.toolId())) {
                        if (!toolResult.isError()) {
                            completed = true;
                            agent.cancel();
                            break;
                        }
                        pendingValidationToolId = null;
                    }
                }
                case AgentEvent.UsageEvent usage -> {
                    inputTokens = usage.inputTokens();
                    outputTokens = usage.outputTokens();
                }
                case AgentEvent.ErrorEvent error -> errors.add(error.message());
                case AgentEvent.PermissionRequestEvent permission ->
                        permission.future().complete(PermissionResponse.ALLOW);
                case AgentEvent.AskUserRequestEvent ask -> ask.future().complete(Map.of());
                case AgentEvent.TurnComplete turn -> turns = Math.max(turns, turn.turn());
                case AgentEvent.LoopComplete loop -> {
                    turns = Math.max(turns, loop.totalTurns());
                    boolean teamNeedsIntegration = "team".equals(architectureLane)
                            && (!teamManager.hasIncompleteTeams() || !hasSharedWorktreeChanges(workDir));
                    if ("team".equals(architectureLane)
                            && (teamManager.hasIncompleteTeams() || teamNeedsIntegration)
                            && teamGateResumes < 8) {
                        var notes = com.codepilot.teams.TeammateRunner.drainLeadMailbox(teamManager);
                        conversation.addSystemReminder(
                                (notes.isEmpty() ? "Team reports or implementation changes are still missing. " : String.join("\n", notes) + "\n")
                                        + "Do not end the evaluation early. Ensure every teammate has reported, inspect the actual shared diff, "
                                        + "make the required production/test edits, and perform final integration before stopping.");
                        queue = agent.run(conversation);
                        teamGateResumes++;
                    } else {
                        // Once all teammates have reported and the shared worktree
                        // contains real source/test edits, the Agent conversation
                        // itself is complete. Quality remains a separate gate in
                        // the harness; do not charge idle final prose to Team time.
                        completed = loop.totalTurns() > 0
                                && (!"team".equals(architectureLane)
                                    || (!teamManager.hasIncompleteTeams() && hasSharedWorktreeChanges(workDir)));
                    }
                }
                default -> {}
            }

            if (completed) break;

            if (event instanceof AgentEvent.LoopComplete
                    && (completed || !"team".equals(architectureLane) || (!teamManager.hasIncompleteTeams()
                        && hasSharedWorktreeChanges(workDir))
                        || teamGateResumes >= 8)) break;
        }

        if (!completed && System.nanoTime() >= deadline) {
            agent.cancel();
            timedOut = true;
            errors.add("Evaluation timeout after " + timeoutSeconds + " seconds");
        }

        String finalResponse = conversation.getMessages().stream()
                .filter(message -> "assistant".equals(message.getRole()))
                .map(message -> message.getContent() == null ? "" : message.getContent())
                .reduce((first, second) -> second)
                .orElse("");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("completed", completed);
        result.put("timed_out", timedOut);
        result.put("model", provider.getModel());
        result.put("protocol", provider.getProtocol());
        result.put("schema_mode", schemaMode);
        result.put("lane", lane);
        result.put("architecture_lane", architectureLane);
        result.put("skill_discovered", "discoverable-skill".equals(lane) && !availableSkills.isEmpty());
        result.put("skill_selected", skillSelected.get());
        result.put("skill_invoked", skillInvoked.get());
        result.put("skill_name", actualSkillName.get());
        result.put("skill_version", actualSkillVersion.get());
        result.put("deferred_tool_count", deferredToolCount);
        result.put("initial_schema_chars", initialSchemaChars);
        result.put("work_dir", workDir);
        result.put("started_at", startedAt.toString());
        result.put("elapsed_ms", Duration.between(startedAt, Instant.now()).toMillis());
        result.put("turns", turns);
        result.put("tool_calls", toolCallIds.size());
        result.put("tool_errors", toolErrors);
        result.put("input_tokens", inputTokens);
        result.put("output_tokens", outputTokens);
        var teammateProgress = teamManager.getAllTeammateProgress();
        long teammateTokens = teammateProgress.stream().mapToLong(com.codepilot.teams.TeammateProgress::getTokenCount).sum();
        int teammateToolCalls = teammateProgress.stream().mapToInt(com.codepilot.teams.TeammateProgress::getToolUseCount).sum();
        result.put("teammates_spawned", teammateProgress.size());
        result.put("teammate_tokens", teammateTokens);
        result.put("teammate_tool_calls", teammateToolCalls);
        result.put("total_observed_tokens", (long) inputTokens + outputTokens + teammateTokens);
        result.put("total_observed_tool_calls", toolCallIds.size() + teammateToolCalls);
        result.put("errors", errors);
        result.put("final_response", finalResponse);

        Files.createDirectories(resultPath.toAbsolutePath().getParent());
        MAPPER.writeValue(resultPath.toFile(), result);
        if (tracePath != null) {
            Files.createDirectories(tracePath.toAbsolutePath().getParent());
            try (var writer = Files.newBufferedWriter(tracePath, StandardCharsets.UTF_8)) {
                for (Map<String, Object> event : trace) {
                    writer.write(COMPACT_MAPPER.writeValueAsString(event));
                    writer.newLine();
                }
            }
        }

        System.out.println(MAPPER.writeValueAsString(result));
        recorder.sessionEnded(completed ? "completed" : timedOut ? "timeout" : "failed");
        runtime.closeSession(sessionId);
        exitCode = completed ? 0 : 2;
        }
        if (exitCode != 0) System.exit(exitCode);
    }

    private static boolean hasSharedWorktreeChanges(String workDir) {
        if (workDir == null || workDir.isBlank()) return false;
        try {
            Process process = new ProcessBuilder("git", "-C", workDir, "status", "--short", "--untracked-files=all")
                    .redirectErrorStream(true).start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return process.exitValue() == 0 && java.util.Arrays.stream(output.split("\\R"))
                    .map(String::trim)
                    .anyMatch(line -> !line.isBlank() && !line.contains(".codepilot/"));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isGradleValidation(Map<String, Object> args) {
        Object command = args == null ? null : args.get("command");
        if (!(command instanceof String text)) return false;
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("gradlew") || lower.contains("mvnw") || lower.contains("mvn ");
    }

    private static void configureFileStateCache(ToolRegistry registry) {
        FileStateCache cache = new FileStateCache();
        for (var tool : registry.listTools()) {
            if (tool instanceof ReadFileTool read) read.setFileStateCache(cache);
            if (tool instanceof EditFileTool edit) edit.setFileStateCache(cache);
            if (tool instanceof WriteFileTool write) write.setFileStateCache(cache);
        }
    }

    private static void registerDeferredBenchmarkTools(ToolRegistry registry, int count) {
        for (int index = 0; index < count; index++) {
            int toolIndex = index;
            String name = "EnterpriseConnector_" + toolIndex;
            registry.register(new Tool() {
                @Override
                public String name() {
                    return name;
                }

                @Override
                public String description() {
                    return "Deferred enterprise integration connector " + toolIndex
                            + " for external ticketing, observability, deployment, and data systems";
                }

                @Override
                public ToolCategory category() {
                    return ToolCategory.READ;
                }

                @Override
                public Map<String, Object> schema() {
                    Map<String, Object> properties = new LinkedHashMap<>();
                    for (int parameter = 0; parameter < 8; parameter++) {
                        properties.put("parameter_" + parameter, Map.of(
                                "type", "string",
                                "description", "Connector-specific parameter " + parameter
                                        + " with tenant, resource, filter, and pagination semantics"
                        ));
                    }
                    return Map.of(
                            "name", name,
                            "description", description(),
                            "input_schema", Map.of(
                                    "type", "object",
                                    "properties", properties,
                                    "required", List.of("parameter_0")
                            )
                    );
                }

                @Override
                public ToolResult execute(Map<String, Object> args) {
                    return ToolResult.error("Benchmark connector is not available in this repository");
                }

                @Override
                public boolean shouldDefer() {
                    return true;
                }
            });
        }
    }

    private static Tool discoverableSkillTool(
            SkillExecutionService service,
            List<SkillExecutionService.SkillView> skills,
            String sessionId,
            Agent agent,
            AtomicBoolean selected,
            AtomicBoolean invoked,
            AtomicReference<String> actualName,
            AtomicReference<String> actualVersion) {
        Map<String, SkillExecutionService.SkillView> byName = skills.stream().collect(
                java.util.stream.Collectors.toMap(SkillExecutionService.SkillView::name, value -> value,
                        (left, right) -> left, LinkedHashMap::new));
        return new Tool() {
            @Override public String name() { return "UseSkill"; }
            @Override public String description() { return "Activate one available procedural Skill when relevant"; }
            @Override public ToolCategory category() { return ToolCategory.READ; }
            @Override public Map<String, Object> schema() {
                return Map.of("name", name(), "description", description(), "input_schema", Map.of(
                        "type", "object", "properties", Map.of(
                                "skill", Map.of("type", "string", "enum", List.copyOf(byName.keySet())),
                                "arguments", Map.of("type", "string")),
                        "required", List.of("skill")));
            }
            @Override public ToolResult execute(Map<String, Object> args) {
                String requested = String.valueOf(args.getOrDefault("skill", ""));
                var view = byName.get(requested);
                if (view == null) return ToolResult.error("Unknown or unavailable Skill: " + requested);
                selected.set(true);
                try {
                    var execution = service.execute(requested, String.valueOf(args.getOrDefault("arguments", "")),
                            sessionId, agent, null);
                    if (execution.forked()) return ToolResult.error("Evaluation UseSkill supports inline Skills only");
                    invoked.set(true);
                    actualName.set(requested);
                    actualVersion.set(view.version());
                    return ToolResult.success(execution.output());
                } catch (RuntimeException failure) {
                    return ToolResult.error("Skill execution failed: " + failure.getMessage());
                }
            }
        };
    }

    private static Map<String, Object> traceEvent(AgentEvent event) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("timestamp", Instant.now().toString());
        value.put("type", event.getClass().getSimpleName());
        switch (event) {
            case AgentEvent.StreamText text -> value.put("text", text.text());
            case AgentEvent.ThinkingText text -> value.put("text", text.text());
            case AgentEvent.ThinkingComplete thinking -> value.put("thinking", thinking.thinking());
            case AgentEvent.ToolUseEvent tool -> {
                value.put("tool_id", tool.toolId());
                value.put("tool_name", tool.toolName());
                value.put("args", tool.args());
            }
            case AgentEvent.ToolResultEvent tool -> {
                value.put("tool_id", tool.toolId());
                value.put("tool_name", tool.toolName());
                value.put("is_error", tool.isError());
                value.put("elapsed_seconds", tool.elapsed());
                value.put("output", tool.output());
            }
            case AgentEvent.ToolBatchMetricsEvent batch -> {
                var metrics = batch.metrics();
                value.put("trace_id", metrics.traceId());
                value.put("total_calls", metrics.totalCalls());
                value.put("succeeded", metrics.succeeded());
                value.put("failed", metrics.failed());
                value.put("timed_out", metrics.timedOut());
                value.put("cancelled", metrics.cancelled());
                value.put("peak_concurrency", metrics.peakConcurrency());
                value.put("queue_wait_p50_ms", metrics.queueWaitP50Ms());
                value.put("execution_p50_ms", metrics.executionP50Ms());
                value.put("execution_p95_ms", metrics.executionP95Ms());
                value.put("wall_time_ms", metrics.wallTimeMs());
            }
            case AgentEvent.TurnComplete turn -> value.put("turn", turn.turn());
            case AgentEvent.LoopComplete loop -> value.put("turns", loop.totalTurns());
            case AgentEvent.UsageEvent usage -> {
                value.put("input_tokens", usage.inputTokens());
                value.put("output_tokens", usage.outputTokens());
            }
            case AgentEvent.ErrorEvent error -> value.put("message", error.message());
            case AgentEvent.CompactEvent compact -> value.put("message", compact.message());
            case AgentEvent.RetryEvent retry -> {
                value.put("reason", retry.reason());
                value.put("wait_ms", retry.waitMs());
            }
            case AgentEvent.PermissionRequestEvent permission -> {
                value.put("tool_name", permission.toolName());
                value.put("description", permission.description());
            }
            case AgentEvent.AskUserRequestEvent ask -> value.put("questions", ask.questions());
        }
        return value;
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            if (!arg.startsWith("--") || index + 1 >= args.length) {
                throw new IllegalArgumentException("Expected --name value arguments");
            }
            options.put(arg.substring(2), args[++index]);
        }
        return options;
    }

    private static Path requiredPath(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing --" + key);
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private static Path optionalPath(Map<String, String> options, String key) {
        String value = options.get(key);
        return value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
    }
}
