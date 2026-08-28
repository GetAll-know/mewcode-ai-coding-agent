// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.agent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.agent.profile.AgentProfile;
import com.codepilot.agent.profile.AgentProfiles;
import com.codepilot.compact.provider.CompactionProvider;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.conversation.ThinkingBlock;
import com.codepilot.conversation.ToolResultBlock;
import com.codepilot.conversation.ToolUseBlock;
import com.codepilot.hook.HookEngine;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.llm.StreamContractValidator;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.permission.PermissionMode;
import com.codepilot.permission.PermissionResponse;
import com.codepilot.plan.PlanFile;
import com.codepilot.prompt.PlanModePrompt;
import com.codepilot.prompt.assembly.ContextContributor;
import com.codepilot.prompt.assembly.PromptAssembly;
import com.codepilot.prompt.assembly.PromptSection;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.tool.runtime.ApprovalProvider;
import com.codepilot.tool.runtime.PreToolDecision;
import com.codepilot.tool.runtime.ToolRuntime;
import com.codepilot.tool.runtime.adapter.HookPostInterceptor;
import com.codepilot.tool.runtime.adapter.HookPreInterceptor;
import com.codepilot.tool.runtime.adapter.PermissionPreInterceptor;
import com.codepilot.tool.runtime.adapter.RecoverySnapshotObserver;
import com.codepilot.tool.runtime.adapter.RetryAroundInterceptor;
import com.codepilot.tool.runtime.adapter.TimeoutAroundInterceptor;
import com.codepilot.tool.runtime.adapter.TraceMetricsAroundInterceptor;
import com.codepilot.tool.runtime.adapter.TruncatingResultFinalizer;
import com.codepilot.toolresult.ApplyResult;
import com.codepilot.toolresult.ContentReplacementState;
import com.codepilot.toolresult.ReplacementRecordsIO;
import com.codepilot.toolresult.ToolResultBudget;

import java.nio.file.Path;
import java.nio.file.Paths;

import java.util.*;
import java.util.concurrent.*;

public class Agent implements com.codepilot.skill.SkillHost, AutoCloseable {
    private static final long STREAM_IDLE_TIMEOUT_SECONDS = Math.max(30L, Math.min(600L,
            Long.getLong("codepilot.streamIdleTimeoutSeconds", 120L)));

    private static final int MAX_TOKENS_CEILING = 64_000;
    private static final int MAX_OUTPUT_RECOVERIES = 3;

    private final LlmClient client;
    private final ToolRegistry registry;
    private final String protocol;
    private final String model;
    private final int contextWindow;
    private final int maxOutput;
    private PermissionChecker checker;
    private HookEngine hookEngine;
    private int maxIterations;
    private String workDir;
    private ToolExecutionPolicy toolExecutionPolicy = ToolExecutionPolicy.defaults();
    private final java.util.concurrent.atomic.AtomicReference<ExecutionCancellation> activeCancellation =
            new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<Thread> activeLoopThread =
            new java.util.concurrent.atomic.AtomicReference<>();
    private com.codepilot.runtime.plugin.Registration ownedToolSet =
            com.codepilot.runtime.plugin.Registration.noop();
    private com.codepilot.runtime.plugin.Registration ownedRuntime =
            com.codepilot.runtime.plugin.Registration.noop();
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String lastTerminationReason = "not-started";
    /**
     * Session log id for the on-disk transcript. Plumbed so that an in-loop
     * compaction can append a compact_boundary record into the same session file
     * (enabling resume to rebuild the compacted state). Null for sub-agents /
     * one-shot callers that should not write boundaries into the main session.
     */
    private String sessionId;
    private String agentId = "";
    private java.util.function.Supplier<List<String>> notificationFn;

    private java.util.function.Predicate<String> toolNameFilter;
    private AgentProfile profile = AgentProfiles.CODING;
    private String instructions = "";
    private String systemPrompt = "";
    private com.codepilot.session.event.SessionEventRecorder sessionRecorder;
    private com.codepilot.runtime.plugin.ServiceScope runtimeAgentScope;
    private String runtimeProfileId = "";
    private String runtimeProjectId = "";
    private java.util.List<com.codepilot.runtime.spi.TurnContextContributor> turnContextContributors = List.of();
    private com.codepilot.memory.v2.api.WorkingMemoryReader workingMemoryReader =
            com.codepilot.memory.v2.api.WorkingMemoryReader.empty();
    private final java.util.Set<String> injectedMemoryIds = new java.util.LinkedHashSet<>();
    private final java.util.Deque<com.codepilot.memory.v2.api.ToolActivity> recentToolActivity =
            new java.util.ArrayDeque<>();
    private final Queue<PromptSection> pendingContextSections = new ConcurrentLinkedQueue<>();
    private CompactionProvider compactionProvider = CompactionProvider.legacy();

    /**
     * Real API-usage anchor for the compaction decision. Refreshed after each
     * stream ends with the provider-reported usage; null until the first turn
     * reports usage, so the compactor falls back to character estimation on a
     * cold start; the provider converts this anchor for its implementation.
     */
    private CompactionProvider.UsageAnchor usageAnchor;

    /**
     * Per-conversation-thread tool-result decision log. Carries across
     * iterations so Anthropic's prompt cache sees byte-stable prefixes.
     * Forks (see {@code AgentTool}) clone this for their child agent.
     */
    private ContentReplacementState replacementState = new ContentReplacementState();

    public ContentReplacementState getReplacementState() { return replacementState; }
    public void setReplacementState(ContentReplacementState state) { this.replacementState = state; }

    /**
     * Holds the snapshots needed to rebuild working context after Layer 2
     * collapses the conversation: most-recent file reads + skill SOPs.
     * Recorded on each ReadFile / skill call; consumed by the compaction provider
     * when the threshold trips.
     */
    private final com.codepilot.compact.RecoveryState recoveryState =
            new com.codepilot.compact.RecoveryState();

    public com.codepilot.compact.RecoveryState getRecoveryState() { return recoveryState; }

    private com.codepilot.filehistory.FileHistory fileHistory;
    public void setFileHistory(com.codepilot.filehistory.FileHistory fh) { this.fileHistory = fh; }
    public com.codepilot.filehistory.FileHistory getFileHistory() { return fileHistory; }

    public ToolRegistry getRegistry() { return registry; }
    public String getProtocol() { return protocol; }

    public Agent(LlmClient client, ToolRegistry registry, String protocol, ProviderConfig cfg) {
        this.client = client;
        this.registry = registry;
        this.protocol = protocol;
        this.model = cfg.getModel();
        this.contextWindow = cfg.resolvedContextWindow();
        this.maxOutput = cfg.resolvedMaxOutputTokens();
    }

    public void setChecker(PermissionChecker checker) {
        this.checker = checker;
        if (checker != null && profile != AgentProfiles.CODING) checker.setMode(profile.permissionMode());
    }
    public void setHookEngine(HookEngine hookEngine) { this.hookEngine = hookEngine; }
    public void setMaxIterations(int max) { this.maxIterations = max; }
    public void setToolExecutionPolicy(ToolExecutionPolicy policy) {
        this.toolExecutionPolicy = policy == null ? ToolExecutionPolicy.defaults() : policy;
    }
    public void setWorkDir(String workDir) { this.workDir = workDir; }

    /** Returns the isolated repository directory used by this agent. */
    public String getWorkDir() { return workDir; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getSessionId() { return sessionId; }
    public void setAgentId(String agentId) { this.agentId = agentId == null ? "" : agentId; }
    public String getAgentId() { return agentId; }
    public void setNotificationFn(java.util.function.Supplier<List<String>> fn) { this.notificationFn = fn; }

    public void setToolNameFilter(java.util.function.Predicate<String> filter) { this.toolNameFilter = filter; }
    public void setProfile(AgentProfile profile) {
        this.profile = Objects.requireNonNull(profile, "agent profile");
        if (checker != null) checker.setMode(profile.permissionMode());
        if (profile.maxIterations() > 0) maxIterations = profile.maxIterations();
    }
    public AgentProfile getProfile() { return profile; }
    @Override public void activateSkill(String name, String body) {
        enqueueContextSection("skill.active." + name, 240, body);
    }
    @Override public void setToolFilter(java.util.function.Predicate<String> filter) {
        if (filter == null) return;
        toolNameFilter = toolNameFilter == null ? filter : toolNameFilter.and(filter);
    }
    @Override public ToolRegistry toolRegistry() { return registry; }
    @Override public boolean isToolAllowed(String name) {
        if (registry.get(name) == null || profile.deniedTools().contains(name)) return false;
        return profile.allowedTools().isEmpty() || profile.allowedTools().contains(name);
    }
    @Override public void recordSkillInvocation(com.codepilot.skill.SkillHost.Invocation invocation,
                                                String body) {
        recoveryState.recordSkillInvocation(invocation.name(), body);
        recordSession(() -> sessionRecorder.record(
                com.codepilot.session.event.EventTypes.SKILL_INVOKED, false,
                Map.of("name", invocation.name(), "version", invocation.version(),
                        "mode", invocation.mode(), "source", invocation.source(),
                        "allowed_tools", invocation.allowedTools(), "body", body)));
    }
    public void restoreSkill(String name, String body, List<String> allowedTools) {
        activateSkill(name, body);
        recoveryState.recordSkillInvocation(name, body);
        if (allowedTools != null && !allowedTools.isEmpty()) {
            Set<String> allowed = Set.copyOf(allowedTools);
            setToolFilter(allowed::contains);
        }
    }
    public void setInstructions(String instructions) { this.instructions = instructions; }
    public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt == null ? "" : systemPrompt; }
    public void setSessionRecorder(com.codepilot.session.event.SessionEventRecorder recorder) {
        this.sessionRecorder = recorder;
    }
    public void setTurnContextRuntime(com.codepilot.runtime.plugin.ServiceScope agentScope,
                                      String profileId, String projectId,
                                      java.util.Collection<? extends com.codepilot.runtime.spi.TurnContextContributor> contributors,
                                      com.codepilot.memory.v2.api.WorkingMemoryReader reader) {
        this.runtimeAgentScope = agentScope;
        this.runtimeProfileId = profileId == null ? "" : profileId;
        this.runtimeProjectId = projectId == null ? "" : projectId;
        this.turnContextContributors = contributors == null ? List.of() : List.copyOf(contributors);
        this.workingMemoryReader = reader == null
                ? com.codepilot.memory.v2.api.WorkingMemoryReader.empty() : reader;
    }
    public void setOwnedToolSet(com.codepilot.runtime.plugin.Registration registration) {
        ownedToolSet = registration == null ? com.codepilot.runtime.plugin.Registration.noop() : registration;
    }
    public void setOwnedRuntime(com.codepilot.runtime.plugin.Registration registration) {
        ownedRuntime = registration == null ? com.codepilot.runtime.plugin.Registration.noop() : registration;
    }
    public void setCompactionProvider(CompactionProvider provider) {
        this.compactionProvider = Objects.requireNonNull(provider, "compaction provider");
    }
    public void enqueueContextSection(String id, int order, String content) {
        if (content == null || content.isBlank()) return;
        pendingContextSections.add(new PromptSection(id, order, 200_000,
                PromptSection.Target.CONTEXT, content));
    }
    public HookEngine getHookEngine() { return hookEngine; }

    public BlockingQueue<AgentEvent> run(ConversationManager conv) {
        lastTerminationReason = "running";
        var queue = new LinkedBlockingQueue<AgentEvent>(64);
        var cancellation = new ExecutionCancellation();
        activeCancellation.set(cancellation);
        Thread loopThread = Thread.ofVirtual().unstarted(() -> {
            ServiceScope profileScope = registry.createScope(
                    "profile-" + profile.id() + "-" + UUID.randomUUID(),
                    ScopeType.PROFILE, registry.globalScope());
            ServiceScope agentScope = registry.createScope(
                    "agent-" + UUID.randomUUID(), ScopeType.AGENT, profileScope);
            try {
                registry.restrict(profileScope, profile.allowedTools(), profile.deniedTools());
                if (toolNameFilter != null) {
                    Set<String> denied = registry.listTools(agentScope).stream()
                            .map(com.codepilot.tool.Tool::name).filter(toolNameFilter.negate()).collect(
                                    java.util.stream.Collectors.toCollection(LinkedHashSet::new));
                    registry.restrict(agentScope, Set.of(), denied);
                }
                agentLoop(conv, queue, cancellation, agentScope);
            } catch (Exception e) {
                putSafe(queue, new AgentEvent.ErrorEvent("Agent error: " + com.codepilot.security.SensitiveText.error(e)));
            } finally {
                registry.releaseScope(agentScope);
                registry.releaseScope(profileScope);
                activeCancellation.compareAndSet(cancellation, null);
                activeLoopThread.compareAndSet(Thread.currentThread(), null);
            }
        });
        activeLoopThread.set(loopThread);
        loopThread.start();
        return queue;
    }

    public void cancel() {
        ExecutionCancellation cancellation = activeCancellation.get();
        if (cancellation != null) cancellation.cancel();
        Thread thread = activeLoopThread.get();
        if (thread != null) thread.interrupt();
    }

    @Override public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        cancel();
        Thread thread = activeLoopThread.get();
        Exception failure = null;
        if (thread != null && thread != Thread.currentThread()) {
            thread.join(5_000);
            if (thread.isAlive()) failure = new IllegalStateException("agent loop did not stop");
        }
        try { ownedRuntime.close(); }
        catch (Exception closeFailure) {
            if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
        }
        try { ownedToolSet.close(); }
        catch (Exception closeFailure) {
            if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
        }
        if (failure != null) throw failure;
    }

    private void agentLoop(ConversationManager conv, BlockingQueue<AgentEvent> queue,
                           ExecutionCancellation cancellation, ServiceScope toolScope) {
        String durableTurnId = java.util.UUID.randomUUID().toString();
        recordSession(() -> sessionRecorder.turnStarted(durableTurnId));
        var promptAssembly = new PromptAssembly(systemPrompt);
        if (instructions != null && !instructions.isBlank()) {
            int instructionOrder = com.codepilot.prompt.InstructionPolicy.order(
                    com.codepilot.prompt.InstructionPolicy.Source.CURRENT_INSTRUCTIONS);
            promptAssembly.register(ContextContributor.fixed("project.instructions", instructionOrder, true,
                    new PromptSection("project.instructions", instructionOrder, 100_000,
                            PromptSection.Target.CONTEXT, "# codepilotMd\n" + instructions)));
        }
        var assembledPrompt = promptAssembly.assemble(new ContextContributor.Context(
                workDir, 0, Map.of("model", providerModel(), "protocol", protocol)));
        conv.injectPromptContext(assembledPrompt.contextSections().stream()
                .map(PromptSection::content).toList());

        int totalInput = 0, totalOutput = 0;
        int outputRecoveries = 0;
        boolean maxTokensEscalated = false;

        int contextRetries = 0;
        boolean loopCompleted = false;
        int lastIteration = 0;
        var convergenceGuard = new TaskConvergenceGuard();

        try {
        for (int iteration = 1; ; iteration++) {
            lastIteration = iteration;
            if (maxIterations > 0 && iteration > maxIterations) {
                lastTerminationReason = "iteration-limit";
                putSafe(queue, new AgentEvent.ErrorEvent(
                        "Agent reached maximum iterations (%d)".formatted(maxIterations)));
                break;
            }

            if (Thread.currentThread().isInterrupted()) { lastTerminationReason = "interrupted"; break; }
            if (cancellation.isCancelled()) { lastTerminationReason = "cancelled"; break; }

            final int durableStep = iteration;
            recordSession(() -> sessionRecorder.stepStarted(durableTurnId, durableStep));

            var iterationAssembly = new PromptAssembly("");

            // Drain background task notifications through a named context section.
            if (notificationFn != null) {
                int notificationIndex = 0;
                for (String note : notificationFn.get()) {
                    iterationAssembly.register(ContextContributor.fixed(
                            "notification." + notificationIndex, 500 + notificationIndex, false,
                            new PromptSection("notification." + notificationIndex,
                                    500 + notificationIndex, 100_000,
                                    PromptSection.Target.CONTEXT, note)));
                    notificationIndex++;
                }
            }

            PromptSection pendingSection;
            while ((pendingSection = pendingContextSections.poll()) != null) {
                PromptSection captured = pendingSection;
                iterationAssembly.register(ContextContributor.fixed(
                        "pending." + captured.id(), captured.order(), false, captured));
            }

            // Compute the tool schemas once per iteration so the recovery
            // attachment (when compact fires) and the Stream call below see
            // the same set. Skill filters can only change between iterations.
            var iterToolSchemas = registry.getAllSchemas(protocol, toolScope);

            // Auto-compact check
            try {
                String wd = workDir != null ? workDir : System.getProperty("user.dir");
                var compactResult = compactionProvider.manage(new CompactionProvider.Request(
                        conv, client, contextWindow, maxOutput, wd, legacyCompactionSessionId(),
                        recoveryState, iterToolSchemas, usageAnchor));
                String compactMsg = compactResult.message();
                if (compactMsg != null && !compactMsg.isEmpty()) {
                    putSafe(queue, new AgentEvent.CompactEvent(compactMsg));
                    recordCompaction(compactResult, durableStep);
                }
                // A Layer 2 compaction collapses the conversation, so the prior
                // anchor (counted against the old message list) no longer aligns;
                // drop it and let the next stream re-anchor on real usage.
                if (compactResult.compacted()) {
                    usageAnchor = null;
                    injectedMemoryIds.clear();
                }
            } catch (Exception ignored) {}

            // Inject deferred tool names as system reminder
            var deferredNames = registry.getDeferredToolNames(toolScope);
            if (!deferredNames.isEmpty()) {
                var sb = new StringBuilder();
                sb.append("The following deferred tools are available via ToolSearch. ");
                sb.append("Their schemas are NOT loaded - use ToolSearch with ");
                sb.append("query \"select:<name>[,<name>...]\" to load tool schemas before calling them:\n");
                for (var dn : deferredNames) {
                    sb.append(dn).append("\n");
                }
                iterationAssembly.register(ContextContributor.fixed("tools.deferred", 300, false,
                        new PromptSection("tools.deferred", 300, 50_000,
                                PromptSection.Target.CONTEXT, sb.toString())));
            }

            // Plan mode: inject structured workflow reminder
            if (checker != null && checker.getMode() == PermissionMode.PLAN) {
                String wd = workDir != null ? workDir : System.getProperty("user.dir");
                String planPath = PlanFile.getOrCreatePlanPath(wd);
                checker.setPlanFilePath(planPath);
                boolean planExists = PlanFile.planExists();
                String reminder = PlanModePrompt.buildReminder(planPath, planExists, iteration);
                iterationAssembly.register(ContextContributor.fixed("plan.workflow", 400, true,
                        new PromptSection("plan.workflow", 400, 100_000,
                                PromptSection.Target.CONTEXT, reminder)));
            }

            if (!turnContextContributors.isEmpty() && runtimeAgentScope != null) {
                var working = readWorkingMemory(durableTurnId);
                var visibleMemorySignals = visibleMemorySignals(conv);
                var turnRequest = new com.codepilot.runtime.spi.TurnContextContributor.Request(
                        runtimeProfileId, runtimeProjectId, agentId, sessionId, durableTurnId,
                        latestUserQuery(conv), working, List.copyOf(recentToolActivity),
                        Set.copyOf(injectedMemoryIds), visibleMemorySignals.contentHashes(),
                        visibleMemorySignals.normalizedKeys(), remainingContextTokens(),
                        Map.of("iteration", iteration, "compacted", working.compacted(),
                                "modelContextWindow", contextWindow));
                for (var result : com.codepilot.runtime.spi.TurnContextAggregator.aggregate(
                        runtimeAgentScope, turnRequest, turnContextContributors)) {
                    var contribution = result.contribution();
                    if (!contribution.degradedReason().isBlank()) {
                        String reason = contribution.degradedReason();
                        recordSession(() -> sessionRecorder.record(
                                com.codepilot.session.event.EventTypes.MEMORY_RECALL_DEGRADED, true,
                                Map.of("source", result.contributorId(), "reason", reason)));
                    }
                    if (contribution.content().isBlank()) continue;
                    iterationAssembly.register(ContextContributor.fixed(
                            "turn." + result.contributorId(), result.order(), false,
                            new PromptSection("turn." + result.contributorId(), result.order(),
                                    200_000, PromptSection.Target.CONTEXT, contribution.content())));
                    var ids = contribution.itemIds();
                    recordSession(() -> sessionRecorder.memoryContextInjected(
                            durableTurnId, ids, contribution.tokenCount(), contribution.policyVersion()));
                    injectedMemoryIds.addAll(ids);
                }
            }

            var iterationContext = iterationAssembly.assemble(new ContextContributor.Context(
                    workDir, iteration, Map.of("model", providerModel(), "protocol", protocol)));
            for (PromptSection section : iterationContext.contextSections()) {
                conv.addSystemReminder(section.content());
            }
            for (var failure : iterationContext.optionalFailures()) {
                recordSession(() -> sessionRecorder.contextInjected(
                        "contributor-failure:" + failure.contributorId(), failure.reason()));
            }

            // Reuse the schema list computed at the top of the iteration so
            // both the recovery attachment and the LLM call agree on what's
            // wired up.
            var tools = iterToolSchemas;
            // Layer 1: apply tool-result budget. Returns a fresh
            // ConversationManager with replacements baked in; `conv` is
            // never mutated. All writes that happened earlier this iteration
            // (system reminders, plan-mode reminders, deferred-tool notices)
            // are reflected in apiConv because Apply rebuilds the manager
            // from conv.getMessages().
            Path sessionDir = Paths.get(workDir == null ? "." : workDir, ".codepilot/session");
            ApplyResult applied = ToolResultBudget.apply(conv, sessionDir, replacementState);
            if (!applied.newRecords().isEmpty()) {
                try {
                    ReplacementRecordsIO.append(sessionDir, applied.newRecords());
                } catch (Exception ignored) {
                    // Best-effort transcript persistence; in-memory state is
                    // authoritative for this process lifetime.
                }
            }
            String requestId = durableTurnId + ":" + durableStep;
            var durableTools = tools;
            recordSession(() -> sessionRecorder.requestHeader(requestId,
                    providerModel(), protocol, assembledPrompt.systemPrompt(),
                    applied.apiConv(), durableTools));
            recordSession(() -> sessionRecorder.requestContext(
                    requestId, applied.apiConv(), durableTools));
            var streamQueue = client.stream(applied.apiConv(), tools);

            // Consume stream events, collect tool calls
            var text = new StringBuilder();
            var thinkingBlocks = new ArrayList<ThinkingBlock>();
            var toolCalls = new ArrayList<ToolCallInfo>();
            String stopReason = "end_turn";
            int turnInput = 0, turnOutput = 0;
            int turnCacheRead = 0, turnCacheCreation = 0;
            boolean streamError = false;
            var streamContract = new StreamContractValidator(protocol);

            while (true) {
                StreamEvent event;
                try {
                    event = streamQueue.poll(STREAM_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }

                if (event == null) {
                    putSafe(queue, new AgentEvent.ErrorEvent(
                            "Stream timeout after " + STREAM_IDLE_TIMEOUT_SECONDS + " seconds of inactivity"));
                    return;
                }

                var contractViolation = streamContract.accept(event);
                if (contractViolation.isPresent()) {
                    lastStreamError = contractViolation.get().message();
                    putSafe(queue, new AgentEvent.ErrorEvent(lastStreamError));
                    streamError = true;
                    break;
                }

                switch (event) {
                    case StreamEvent.TextDelta td -> {
                        text.append(td.text());
                        recordSession(() -> sessionRecorder.assistantChunk(td.text()));
                        putSafe(queue, new AgentEvent.StreamText(td.text()));
                    }
                    case StreamEvent.ThinkingDelta td ->
                            putSafe(queue, new AgentEvent.ThinkingText(td.text()));
                    case StreamEvent.ThinkingComplete tc -> {
                        thinkingBlocks.add(new ThinkingBlock(tc.thinking(), tc.signature()));
                        putSafe(queue, new AgentEvent.ThinkingComplete(tc.thinking(), tc.signature()));
                    }
                    case StreamEvent.ToolCallStart tcs ->
                            putSafe(queue, new AgentEvent.ToolUseEvent(tcs.toolId(), tcs.toolName(), Map.of()));
                    case StreamEvent.ToolCallDelta tcd -> {}
                    case StreamEvent.ToolCallComplete tcc -> {
                        toolCalls.add(new ToolCallInfo(tcc.toolId(), tcc.toolName(), tcc.arguments()));
                        putSafe(queue, new AgentEvent.ToolUseEvent(
                                tcc.toolId(), tcc.toolName(), tcc.arguments()));
                    }
                    case StreamEvent.StreamEnd se -> {
                        stopReason = se.stopReason();
                        turnInput = se.inputTokens();
                        turnOutput = se.outputTokens();
                        turnCacheRead = se.cacheReadTokens();
                        turnCacheCreation = se.cacheCreationTokens();
                    }
                    case StreamEvent.Error err -> {
                        lastStreamError = err.message();
                        recordSession(() -> sessionRecorder.requestFailed(err.message()));
                        putSafe(queue, new AgentEvent.ErrorEvent(err.message()));
                        streamError = true;
                    }
                }

                if (event instanceof StreamEvent.StreamEnd || event instanceof StreamEvent.Error) break;
            }

            // Error recovery
            if (streamError) {
                var lastErr = events_drain_last_error(queue);
                if (lastErr != null && (lastErr.contains("context") || lastErr.contains("too long")
                        || lastErr.contains("prompt"))) {
                    if (contextRetries < 3) {
                        contextRetries++;
                        recordSession(() -> sessionRecorder.retry("context too long", 0));
                        putSafe(queue, new AgentEvent.RetryEvent("Context too long, compacting...", 0));
                        try {
                            String wdForce = workDir != null ? workDir : System.getProperty("user.dir");
                            var forced = compactionProvider.force(new CompactionProvider.Request(
                                    conv, client, contextWindow, maxOutput, wdForce,
                                    legacyCompactionSessionId(), recoveryState, iterToolSchemas, usageAnchor));
                            if (forced.compacted()) {
                                usageAnchor = null;
                                injectedMemoryIds.clear();
                                recordCompaction(forced, durableStep);
                            }
                        } catch (Exception ignored) {}
                        continue;
                    }
                }
                if (lastErr != null && lastErr.toLowerCase().contains("rate limit")) {
                    recordSession(() -> sessionRecorder.retry("rate limited", 5000));
                    putSafe(queue, new AgentEvent.RetryEvent("Rate limited, waiting 5s...", 5000));
                    try { Thread.sleep(5000); } catch (InterruptedException e) { break; }
                    continue;
                }
                break;
            }

            totalInput += turnInput;
            totalOutput += turnOutput;
            final int durableInput = totalInput;
            final int durableOutput = totalOutput;
            final int durableCacheRead = turnCacheRead;
            final int durableCacheCreation = turnCacheCreation;
            recordSession(() -> sessionRecorder.usage(
                    durableInput, durableOutput, durableCacheRead, durableCacheCreation));
            putSafe(queue, new AgentEvent.UsageEvent(totalInput, totalOutput));

            // Max tokens handling
            if ("max_tokens".equals(stopReason)) {
                if (!maxTokensEscalated) {
                    maxTokensEscalated = true;
                    client.setMaxOutputTokens(MAX_TOKENS_CEILING);
                    if (!text.isEmpty()) {
                        var durableThinking = List.copyOf(thinkingBlocks);
                        String durableText = text.toString();
                        recordSession(() -> sessionRecorder.assistantMessage(durableText, durableThinking));
                        conv.addAssistantFull(text.toString(), thinkingBlocks, List.of());
                        conv.addUserMessage("Output token limit hit. Resume directly from where you stopped. Do not apologize or repeat previous content. Pick up mid-thought if needed.");
                    }
                    putSafe(queue, new AgentEvent.RetryEvent("max_tokens escalation", 0));
                    continue;
                } else if (outputRecoveries < MAX_OUTPUT_RECOVERIES) {
                    outputRecoveries++;
                    var durableThinking = List.copyOf(thinkingBlocks);
                    String durableText = text.toString();
                    recordSession(() -> sessionRecorder.assistantMessage(durableText, durableThinking));
                    conv.addAssistantFull(text.toString(), thinkingBlocks, List.of());
                    conv.addUserMessage("Output token limit hit. Resume directly from where you stopped. Break remaining work into smaller pieces.");
                    putSafe(queue, new AgentEvent.RetryEvent(
                            "max_tokens recovery %d/%d".formatted(outputRecoveries, MAX_OUTPUT_RECOVERIES), 0));
                    continue;
                }
                // Exhausted: fall through to normal completion
            } else {
                outputRecoveries = 0;
            }

            // Save assistant message to conversation
            var toolUseBlocks = toolCalls.stream()
                    .map(tc -> new ToolUseBlock(tc.toolId, tc.toolName, tc.args))
                    .toList();
            String durableAssistantText = text.toString();
            var durableThinking = List.copyOf(thinkingBlocks);
            recordSession(() -> sessionRecorder.assistantMessage(
                    durableAssistantText, durableThinking));
            for (var toolCall : toolCalls) {
                recordSession(() -> sessionRecorder.toolCall(
                        toolCall.toolId, toolCall.toolName, toolCall.args));
            }
            conv.addAssistantFull(text.toString(), thinkingBlocks, toolUseBlocks);

            // Re-anchor the compaction estimate on this turn's real usage. The
            // baseline = input + cacheRead + cacheCreation + output covers the
            // sent context and the assistant message just appended; messages
            // added after this point (tool results, next user turn) are
            // estimated incrementally on top. A cache hit reports a small real
            // input, so the anchor tracks the true window far better than the
            // raw character estimate.
            if (turnInput > 0 || turnOutput > 0 || turnCacheRead > 0 || turnCacheCreation > 0) {
                int baseline = turnInput + turnCacheRead + turnCacheCreation + turnOutput;
                usageAnchor = new CompactionProvider.UsageAnchor(
                        baseline, conv.size());
            }

            // No tool calls → done
            if (toolCalls.isEmpty()) {
                if (fileHistory != null) {
                    String summary = text.length() > 60 ? text.substring(0, 60) + "..." : text.toString();
                    fileHistory.makeSnapshot(conv.size(), summary);
                }
                // No TurnComplete on the terminal (no-tool) turn — aligning Go
                // (agent.go emits only LoopComplete here). The TUI's TurnComplete
                // handler flushes+clears streamBuf without persisting; if we emitted
                // it first, LoopComplete would see an empty buffer and the final
                // assistant message would never be saved to the session file.
                recordSession(() -> sessionRecorder.stepEnded(
                        durableTurnId, durableStep, "completed"));
                loopCompleted = true;
                break;
            }

            // Execute tool calls
            var executor = new StreamingExecutor(createToolRuntime(queue, toolScope), queue,
                    toolExecutionPolicy, cancellation, agentId);
            var callInfos = toolCalls.stream()
                    .map(tc -> new StreamingExecutor.ToolCallInfo(tc.toolId, tc.toolName, tc.args))
                    .toList();

            var convergenceDecision = convergenceGuard.beforeExecute(callInfos);
            if (convergenceDecision.action() != TaskConvergenceGuard.Action.EXECUTE) {
                String message = convergenceDecision.message();
                var blockedResults = callInfos.stream()
                        .map(call -> new ToolResultBlock(call.toolId(), message, true))
                        .toList();
                conv.addToolResultsMessage(blockedResults);
                for (var call : callInfos) {
                    recordSession(() -> sessionRecorder.toolResult(
                            call.toolId(), call.toolName(), message, true, 0));
                    putSafe(queue, new AgentEvent.ToolResultEvent(
                            call.toolId(), call.toolName(), message, true, 0));
                }

                if (convergenceDecision.action() == TaskConvergenceGuard.Action.WARN) {
                    recordSession(() -> sessionRecorder.stepEnded(
                            durableTurnId, durableStep, "warning"));
                    putSafe(queue, new AgentEvent.RetryEvent(message, 0));
                    putSafe(queue, new AgentEvent.TurnComplete(iteration));
                    continue;
                }

                putSafe(queue, new AgentEvent.ErrorEvent(message));
                recordSession(() -> sessionRecorder.stepEnded(
                        durableTurnId, durableStep, "failed"));
                putSafe(queue, new AgentEvent.TurnComplete(iteration));
                loopCompleted = true;
                break;
            }

            var batchResult = executor.executeBatch(callInfos);
            var results = batchResult.results();
            for (int resultIndex = 0; resultIndex < results.size(); resultIndex++) {
                var durableResult = results.get(resultIndex);
                var durableCall = callInfos.get(resultIndex);
                recordSession(() -> sessionRecorder.toolResult(
                        durableResult.toolId(), durableCall.toolName(), durableResult.output(),
                        durableResult.isError(), durableResult.executionNanos() / 1_000_000));
                rememberToolActivity(durableCall.toolName(), !durableResult.isError());
            }
            putSafe(queue, new AgentEvent.ToolBatchMetricsEvent(batchResult.metrics()));
            convergenceGuard.recordOutcome(callInfos, results);

            // Add results to conversation
            var resultBlocks = results.stream()
                    .map(r -> new ToolResultBlock(r.toolId(), r.output(), r.isError()))
                    .toList();
            conv.addToolResultsMessage(resultBlocks);

            boolean exitPlanCalled = toolCalls.stream()
                    .anyMatch(tc -> "ExitPlanMode".equals(tc.toolName));
            if (exitPlanCalled) {
                recordSession(() -> sessionRecorder.stepEnded(
                        durableTurnId, durableStep, "completed"));
                putSafe(queue, new AgentEvent.TurnComplete(iteration));
                loopCompleted = true;
                break;
            }

            recordSession(() -> sessionRecorder.stepEnded(
                    durableTurnId, durableStep, "completed"));
            putSafe(queue, new AgentEvent.TurnComplete(iteration));
        }
        } catch (RuntimeException failure) {
            lastTerminationReason = "failed";
            putSafe(queue, new AgentEvent.ErrorEvent("Agent error: "
                    + com.codepilot.security.SensitiveText.error(failure)));
        } finally {
            String status = cancellation.isCancelled() || Thread.currentThread().isInterrupted()
                    ? "cancelled" : (loopCompleted ? "completed" : "stopped");
            try {
                recordSession(() -> sessionRecorder.turnEnded(durableTurnId, status));
            } catch (RuntimeException recordingFailure) {
                putSafe(queue, new AgentEvent.ErrorEvent(com.codepilot.security.SensitiveText.error(recordingFailure)));
            }
            putSafe(queue, new AgentEvent.LoopComplete(loopCompleted ? lastIteration : 0));
            if (loopCompleted) lastTerminationReason = "completed";
        }
    }
    public String lastTerminationReason() { return lastTerminationReason; }

    private com.codepilot.memory.v2.api.WorkingMemorySnapshot readWorkingMemory(String turnId) {
        try { return workingMemoryReader.snapshot(sessionId, turnId); }
        catch (Exception ignored) { return com.codepilot.memory.v2.api.WorkingMemorySnapshot.empty(); }
    }

    private int remainingContextTokens() {
        int used = usageAnchor == null ? 0 : usageAnchor.baselineTokens();
        return Math.max(0, contextWindow - maxOutput - used);
    }

    private static String latestUserQuery(ConversationManager conversation) {
        var messages = conversation.getMessages();
        for (int index = messages.size() - 1; index >= 0; index--) {
            var message = messages.get(index);
            String content = message.getContent();
            if ("user".equals(message.getRole()) && content != null && !content.isBlank()
                    && !content.startsWith("<system-reminder>") && message.getToolResults() == null) {
                return content;
            }
        }
        return "";
    }

    private static VisibleMemorySignals visibleMemorySignals(ConversationManager conversation) {
        var hashes = new LinkedHashSet<String>();
        var keys = new LinkedHashSet<String>();
        for (var message : conversation.getMessages()) {
            if (!"user".equals(message.getRole())) continue;
            String content = message.getContent();
            if (content != null && !content.isBlank() && !content.startsWith("<system-reminder>")) {
                addVisibleMemorySignal(content, hashes, keys);
            }
            if (message.getToolResults() != null) {
                for (var result : message.getToolResults()) {
                    addVisibleMemorySignal(result.content(), hashes, keys);
                }
            }
        }
        return new VisibleMemorySignals(Set.copyOf(hashes), Set.copyOf(keys));
    }

    private static void addVisibleMemorySignal(String content, Set<String> hashes, Set<String> keys) {
        if (content == null || content.isBlank()) return;
        String normalized = content.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.isBlank()) return;
        keys.add(normalized);
        content.lines().map(String::strip).filter(line -> !line.isBlank())
                .map(line -> line.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))
                .forEach(keys::add);
        try {
            hashes.add(java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("SHA-256").digest(normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private record VisibleMemorySignals(Set<String> contentHashes, Set<String> normalizedKeys) { }

    private void rememberToolActivity(String name, boolean succeeded) {
        recentToolActivity.addLast(new com.codepilot.memory.v2.api.ToolActivity(name, succeeded));
        while (recentToolActivity.size() > 12) recentToolActivity.removeFirst();
    }

    private ToolRuntime createToolRuntime(BlockingQueue<AgentEvent> queue, ServiceScope scope) {
        ApprovalProvider approval = (execution, description) -> {
            var future = new CompletableFuture<PermissionResponse>();
            putSafe(queue, new AgentEvent.PermissionRequestEvent(
                    execution.toolName(), description, future));
            PermissionResponse response;
            try {
                response = future.get(5, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ApprovalProvider.Decision.DENY;
            } catch (Exception e) {
                return ApprovalProvider.Decision.DENY;
            }
            return switch (response) {
                case ALLOW -> ApprovalProvider.Decision.ALLOW;
                case ALLOW_ALWAYS -> ApprovalProvider.Decision.ALLOW_ALWAYS;
                case DENY -> ApprovalProvider.Decision.DENY;
            };
        };
        var runtime = new ToolRuntime(registry, scope, approval);
        if (checker != null) runtime.addPreInterceptor(new PermissionPreInterceptor(checker));
        if (hookEngine != null) {
            runtime.addPreInterceptor(new HookPreInterceptor(hookEngine));
            runtime.addPostInterceptor(new HookPostInterceptor(hookEngine));
        }
        runtime.addAroundInterceptor(new TraceMetricsAroundInterceptor());
        runtime.addAroundInterceptor(new TimeoutAroundInterceptor(toolExecutionPolicy::timeoutFor));
        runtime.addAroundInterceptor(new RetryAroundInterceptor(1, Set.of()));
        runtime.addFinalizer(new TruncatingResultFinalizer(ToolRegistry.MAX_OUTPUT_CHARS));
        runtime.addObserver(new RecoverySnapshotObserver(recoveryState));
        return runtime;
    }

    private void recordCompaction(CompactionProvider.Result result, int step) {
        recordSession(() -> sessionRecorder.record(
                com.codepilot.session.event.EventTypes.COMPACTION_STARTED, false,
                Map.of("step", step, "size_before", result.sizeBefore())));
        recordSession(() -> sessionRecorder.record(
                com.codepilot.session.event.EventTypes.COMPACTION_SUMMARY, false,
                Map.of("step", step, "summary", result.summary())));
        recordSession(() -> sessionRecorder.record(
                com.codepilot.session.event.EventTypes.COMPACTION_ENDED, false,
                Map.of("message", result.message(), "step", step,
                        "size_after", result.sizeAfter())));
    }

    private String lastStreamError;

    private String events_drain_last_error(BlockingQueue<AgentEvent> queue) {
        return lastStreamError;
    }

    private static void putSafe(BlockingQueue<AgentEvent> queue, AgentEvent event) {
        boolean interrupted = false;
        try {
            queue.put(event);
        } catch (InterruptedException e) {
            interrupted = true;
            queue.offer(event);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private record ToolCallInfo(String toolId, String toolName, Map<String, Object> args) {}
    private record ToolCallResult(String toolId, String output, boolean isError) {}

    private String providerModel() {
        return model == null ? "" : model;
    }

    private String legacyCompactionSessionId() {
        return sessionRecorder == null ? sessionId : null;
    }

    private void recordSession(SessionRecordAction action) {
        if (sessionRecorder == null) return;
        try {
            action.record();
        } catch (Exception e) {
            throw new IllegalStateException("failed to record canonical session event", e);
        }
    }

    @FunctionalInterface
    private interface SessionRecordAction {
        void record() throws Exception;
    }
}
