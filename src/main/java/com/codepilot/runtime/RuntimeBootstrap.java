package com.codepilot.runtime;

import com.codepilot.runtime.plugin.*;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.file.Path;
import java.util.function.Consumer;

/** The single production composition root for trusted runtime plugins. */
public final class RuntimeBootstrap {
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(RuntimeBootstrap.class.getName());
    private RuntimeBootstrap() { }

    /** Production launcher used by presentation entry points. */
    public static ProfileApplicationRuntime startProfile(ProfileRuntimeLauncher.Request request) throws Exception {
        ConfigSnapshot runtimeConfig = loadRuntimeConfig(request.workDir());
        return startProfile(new ProfileRequest(
                request.workDir(), request.sessionId(), request.provider(), request.systemPrompt(),
                request.mcpServers(), request.hookConfigs(), request.teams(), request.progress(),
                runtimeConfig.skillEvolution(), runtimeConfig.memory(), runtimeConfig.plugins(), runtimeConfig.source(),
                runtimeConfig.fingerprint(), "default",
                com.codepilot.permission.PermissionMode.DEFAULT));
    }

    private static ConfigSnapshot loadRuntimeConfig(Path workDir) {
        String configured = System.getProperty("codepilot.runtime.config");
        if (configured == null || configured.isBlank()) {
            configured = workDir.resolve(".codepilot").resolve("runtime.yaml").toString();
        }
        Path configPath = Path.of(configured);
        if (!java.nio.file.Files.isRegularFile(configPath)) return ConfigSnapshot.defaults();
        try {
            return ConfigSnapshotLoader.load(configPath);
        } catch (Exception failure) {
            throw new IllegalStateException("invalid runtime configuration: " + configPath, failure);
        }
    }

    public record ProfileRequest(Path workDir, String sessionId,
                                 com.codepilot.config.ProviderConfig provider,
                                 String systemPrompt,
                                 List<com.codepilot.config.McpServerConfig> mcpServers,
                                 List<com.codepilot.config.HookConfig> hookConfigs,
                                 com.codepilot.teams.TeamManager teams,
                                 Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                                 com.codepilot.evolution.SkillEvolutionConfig evolution,
                                 com.codepilot.memory.v2.MemoryConfig memory,
                                 Map<String, Object> pluginSettings,
                                 String configSource,
                                 String configFingerprint,
                                 String profileId,
                                 com.codepilot.permission.PermissionMode permissionMode) {
        public ProfileRequest(Path workDir, String sessionId,
                              com.codepilot.config.ProviderConfig provider, String systemPrompt,
                              List<com.codepilot.config.McpServerConfig> mcpServers,
                              List<com.codepilot.config.HookConfig> hookConfigs, com.codepilot.teams.TeamManager teams,
                              Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                              com.codepilot.evolution.SkillEvolutionConfig evolution) {
            this(workDir,sessionId,provider,systemPrompt,mcpServers,hookConfigs,teams,progress,evolution,
                    com.codepilot.memory.v2.MemoryConfig.defaults(), Map.of(), "profile-request", null,
                    "default", com.codepilot.permission.PermissionMode.DEFAULT);
        }
        public ProfileRequest(Path workDir, String sessionId,
                              com.codepilot.config.ProviderConfig provider, String systemPrompt,
                              List<com.codepilot.config.McpServerConfig> mcpServers,
                              List<com.codepilot.config.HookConfig> hookConfigs, com.codepilot.teams.TeamManager teams,
                              Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                              com.codepilot.evolution.SkillEvolutionConfig evolution,
                              Map<String, Object> pluginSettings) {
            this(workDir, sessionId, provider, systemPrompt, mcpServers, hookConfigs, teams, progress,
                    evolution, com.codepilot.memory.v2.MemoryConfig.defaults(), pluginSettings,
                    "profile-request", null, "default", com.codepilot.permission.PermissionMode.DEFAULT);
        }
        public ProfileRequest(Path workDir, String sessionId,
                              com.codepilot.config.ProviderConfig provider, String systemPrompt,
                              List<com.codepilot.config.McpServerConfig> mcpServers,
                              List<com.codepilot.config.HookConfig> hookConfigs, com.codepilot.teams.TeamManager teams,
                              Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                              com.codepilot.evolution.SkillEvolutionConfig evolution,
                              Map<String, Object> pluginSettings, String configSource,
                              String configFingerprint) {
            this(workDir, sessionId, provider, systemPrompt, mcpServers, hookConfigs, teams, progress,
                    evolution, com.codepilot.memory.v2.MemoryConfig.defaults(), pluginSettings,
                    configSource, configFingerprint, "default", com.codepilot.permission.PermissionMode.DEFAULT);
        }
        public ProfileRequest(Path workDir, String sessionId,
                              com.codepilot.config.ProviderConfig provider, String systemPrompt,
                              List<com.codepilot.config.McpServerConfig> mcpServers,
                              List<com.codepilot.config.HookConfig> hookConfigs, com.codepilot.teams.TeamManager teams,
                              Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                              com.codepilot.evolution.SkillEvolutionConfig evolution,
                              Map<String, Object> pluginSettings, String configSource,
                              String configFingerprint, String profileId) {
            this(workDir, sessionId, provider, systemPrompt, mcpServers, hookConfigs, teams, progress,
                    evolution, com.codepilot.memory.v2.MemoryConfig.defaults(), pluginSettings,
                    configSource, configFingerprint, profileId,
                    com.codepilot.permission.PermissionMode.DEFAULT);
        }
        public ProfileRequest(Path workDir, String sessionId,
                              com.codepilot.config.ProviderConfig provider, String systemPrompt,
                              List<com.codepilot.config.McpServerConfig> mcpServers,
                              List<com.codepilot.config.HookConfig> hookConfigs,
                              com.codepilot.teams.TeamManager teams,
                              Consumer<com.codepilot.subagent.SubAgentProgress> progress,
                              com.codepilot.evolution.SkillEvolutionConfig evolution,
                              Map<String, Object> pluginSettings, String configSource,
                              String configFingerprint, String profileId,
                              com.codepilot.permission.PermissionMode permissionMode) {
            this(workDir, sessionId, provider, systemPrompt, mcpServers, hookConfigs, teams, progress,
                    evolution, com.codepilot.memory.v2.MemoryConfig.defaults(), pluginSettings,
                    configSource, configFingerprint, profileId, permissionMode);
        }
        public ProfileRequest {
            java.util.Objects.requireNonNull(workDir, "workDir");
            if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
            java.util.Objects.requireNonNull(provider, "provider");
            mcpServers = mcpServers == null ? List.of() : List.copyOf(mcpServers);
            hookConfigs = hookConfigs == null ? List.of() : List.copyOf(hookConfigs);
            teams = teams == null ? new com.codepilot.teams.TeamManager() : teams;
            evolution = evolution == null ? com.codepilot.evolution.SkillEvolutionConfig.defaults() : evolution;
            memory = memory == null ? com.codepilot.memory.v2.MemoryConfig.defaults() : memory;
            pluginSettings = pluginSettings == null ? Map.of() : Map.copyOf(pluginSettings);
            configSource = configSource == null || configSource.isBlank() ? "profile-request" : configSource;
            profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
            if (!profileId.matches("[A-Za-z0-9._-]+")) throw new IllegalArgumentException("invalid profile id");
            permissionMode = permissionMode == null ? com.codepilot.permission.PermissionMode.DEFAULT : permissionMode;
        }
    }

    /** Builds one profile and all capability plugins. UI code consumes the resolved handle only. */
    public static ProfileApplicationRuntime startProfile(ProfileRequest request) throws Exception {
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var globalScope = ServiceScope.global("codepilot-global");
        var scope = globalScope.child("profile-" + request.profileId(), ScopeType.PROFILE);
        var manager = new PluginManager(services, events, scope,
                DynamicPluginRuntimeConfig.fromSettings(request.pluginSettings()));
        String workDir = request.workDir().toString();
        Path projectEvolutionRoot = request.workDir().resolve(".codepilot").resolve("skill-evolution");
        Path evolutionRoot = "default".equals(request.profileId()) ? projectEvolutionRoot
                : projectEvolutionRoot.resolve("profiles").resolve(request.profileId());
        var snapshot = new ConfigSnapshot(request.pluginSettings(), request.evolution(), request.memory(),
                request.configSource(), request.configFingerprint());
        LOG.info(() -> "Runtime configuration: " + snapshot.redactedSummary());
        var versions = new com.codepilot.evolution.version.SkillVersionStore(evolutionRoot.resolve("skills"));
        var candidates = new com.codepilot.evolution.candidate.CandidateStore(evolutionRoot.resolve("candidates"));
        var atoms = new com.codepilot.evolution.atom.AtomStore(evolutionRoot.resolve("atoms/atoms.jsonl"));
        var memorySkillBridge = new com.codepilot.evolution.bridge.MemoryProcedureCandidateBridge(
                request.evolution(), atoms, candidates,
                evolutionRoot.resolve("memory-procedure-governance.jsonl"));
        var jobs = new com.codepilot.evolution.job.DistillationJobStore(evolutionRoot.resolve("distillation-jobs.jsonl"));
        var tombstones = new com.codepilot.evolution.governance.SessionTombstoneStore(
                evolutionRoot.resolve("session-tombstones.jsonl"));
        var governance = new com.codepilot.evolution.governance.SessionDataGovernance(
                com.codepilot.session.event.SessionEventRepository.sessionsDir(workDir), tombstones,
                evolutionRoot.resolve("governance-audit.log"));
        Path projectSkillsRoot = request.workDir().resolve(".codepilot").resolve("skills");
        Path installedSkillsRoot = "default".equals(request.profileId()) ? projectSkillsRoot
                : projectSkillsRoot.resolve("profiles").resolve(request.profileId());
        var installer = new com.codepilot.evolution.install.SkillInstallationPlugin(
                versions, installedSkillsRoot);
        var canary = new com.codepilot.evolution.canary.CanaryConfig(
                request.evolution().autoCanary(), false,
                request.evolution().canaryProbability(),
                request.evolution().canaryMinSamplesPerLane(),
                request.evolution().canaryObservationWindow(), null, false);
        var canaryEvaluations = new com.codepilot.evolution.canary.CanaryEvaluationStore(
                evolutionRoot.resolve("canary-evaluations.jsonl"));
        var canaryFeedback = new com.codepilot.evolution.canary.CanaryFeedbackPlugin(
                request.evolution(), canary, canaryEvaluations, versions, installer);
        var review = new com.codepilot.evolution.review.SkillReviewService(candidates, versions, events);
        var generator = new com.codepilot.evolution.synthesis.AutomaticSkillGenerationService(
                request.evolution(), atoms, versions, review,
                new com.codepilot.evolution.synthesis.RuleBasedSkillSynthesizer(), snapshot.fingerprint(), events);
        var coordinator = new com.codepilot.evolution.job.DistillationCoordinatorPlugin(
                request.evolution(), jobs,
                new com.codepilot.evolution.job.DefaultSessionEligibilityPolicy(
                        request.evolution().allowLossySessions(), request.evolution().maxTrajectoryEvents()), job -> {
                    var sessionEvents = com.codepilot.session.event.SessionEventRepository.read(workDir, job.sessionId());
                    var selection = new com.codepilot.evolution.trajectory.TrajectorySource(
                            request.evolution().maxTrajectoryEvents()).select(
                            job.sessionId(), sessionEvents, request.evolution().allowLossySessions());
                    var result = new com.codepilot.evolution.EvolutionPipeline(request.evolution(),
                            new com.codepilot.evolution.atom.RuleBasedAtomizerProvider(), atoms, candidates,
                            com.codepilot.evolution.candidate.ContributionScorer.deterministic(), events)
                            .process(selection, List.of());
                    var toolFactory = services.findSingleton(scope,
                            com.codepilot.runtime.spi.AgentToolRegistryFactory.class).orElseThrow();
                    java.util.List<String> allowedTools;
                    try (var toolSet = toolFactory.create(scope.child(
                            "distillation-validation-" + job.id(), ScopeType.AGENT))) {
                        allowedTools = toolSet.registry().listTools().stream()
                                .map(com.codepilot.tool.Tool::name).toList();
                    }
                    generator.generate(result, id -> {
                        try {
                            var raw = com.codepilot.session.event.SessionEventRepository.read(workDir,id);
                            var source = new com.codepilot.evolution.trajectory.TrajectorySource(
                                    request.evolution().maxTrajectoryEvents()).select(
                                    id, raw, request.evolution().allowLossySessions());
                            return new com.codepilot.evolution.trajectory.TrajectorySanitizer().sanitize(
                                    source, new com.codepilot.evolution.trajectory.SecretRedactor()).trajectory().events();
                        }
                        catch (Exception failure) { throw new IllegalStateException("cannot load synthesis evidence for "+id,failure); }
                    }, allowedTools);
                }, "pipeline-v1", "policy-v1",
                com.codepilot.session.event.SessionEventRepository.sessionsDir(workDir), tombstones,
                request.profileId());
        var status = new com.codepilot.evolution.EvolutionStatusService(
                request.evolution(), atoms, candidates, jobs, coordinator.control(),
                snapshot.source(), snapshot.fingerprint());
        var regeneration = new com.codepilot.evolution.review.SkillRegenerationService(
                request.evolution(), candidates, atoms, versions,
                new com.codepilot.evolution.synthesis.RuleBasedSkillSynthesizer(), snapshot.fingerprint(),
                sessionId -> {
                    try {
                        var raw = com.codepilot.session.event.SessionEventRepository.read(workDir, sessionId);
                        var source = new com.codepilot.evolution.trajectory.TrajectorySource(
                                request.evolution().maxTrajectoryEvents()).select(
                                sessionId, raw, request.evolution().allowLossySessions());
                        return new com.codepilot.evolution.trajectory.TrajectorySanitizer().sanitize(
                                source, new com.codepilot.evolution.trajectory.SecretRedactor()).trajectory().events();
                    } catch (Exception failure) {
                        throw new IllegalStateException("cannot load regeneration evidence for " + sessionId, failure);
                    }
                }, () -> {
                    try {
                        var toolFactory = services.findSingleton(scope,
                                com.codepilot.runtime.spi.AgentToolRegistryFactory.class).orElseThrow();
                        try (var toolSet = toolFactory.create(scope.child(
                                "regeneration-validation-" + java.util.UUID.randomUUID(), ScopeType.AGENT))) {
                            return toolSet.registry().listTools().stream()
                                    .map(com.codepilot.tool.Tool::name).toList();
                        }
                    } catch (Exception failure) {
                        throw new IllegalStateException("cannot resolve regeneration tools", failure);
                    }
                });
        var commandPlugin = new com.codepilot.runtime.plugin.builtin.EvolutionCommandPlugin(
                review, installer, status, governance, request.evolution().retentionDays(), regeneration);
        var builtins = List.<CodePilotPlugin>of(
                new com.codepilot.runtime.plugin.builtin.ConfigurationPlugin(snapshot),
                new com.codepilot.runtime.plugin.builtin.ProcedureCandidateDeliveryPlugin(
                        memorySkillBridge),
                new com.codepilot.runtime.plugin.builtin.MemoryPlugin(
                        request.workDir(), request.provider()),
                new com.codepilot.runtime.plugin.builtin.SessionPlugin(workDir),
                new com.codepilot.runtime.plugin.builtin.PermissionPlugin(request.workDir(), request.permissionMode()),
                new com.codepilot.runtime.plugin.builtin.HookPlugin(request.hookConfigs()),
                new com.codepilot.runtime.plugin.builtin.DataGovernancePlugin(tombstones,governance),
                new com.codepilot.runtime.plugin.builtin.LlmProviderPlugin(request.provider(), request.systemPrompt()),
                new com.codepilot.runtime.plugin.builtin.CoreToolsPlugin(),
                new com.codepilot.runtime.plugin.builtin.TaskPlugin(workDir),
                new com.codepilot.runtime.plugin.builtin.TeamPlugin(request.teams()),
                new com.codepilot.runtime.plugin.builtin.WorktreePlugin(workDir, request.sessionId()),
                new com.codepilot.runtime.plugin.builtin.SubagentPlugin(request.provider(), request.progress()),
                new com.codepilot.runtime.plugin.builtin.ApplicationToolsPlugin(workDir, request.sessionId(), request.provider(), request.teams(), request.progress()),
                new com.codepilot.runtime.plugin.builtin.McpPlugin(request.mcpServers()),
                new com.codepilot.runtime.plugin.builtin.SkillCatalogPlugin(workDir, versions, canary),
                new com.codepilot.runtime.plugin.builtin.SkillExecutionPlugin(),
                new com.codepilot.runtime.plugin.builtin.AgentRuntimePlugin(request.provider(), request.workDir()),
                new com.codepilot.telemetry.TelemetryPlugin(), installer, canaryFeedback, coordinator,
                commandPlugin);
        var selectedPlugins = selectPlugins(
                PluginManager.discover(builtins, Thread.currentThread().getContextClassLoader()),
                request.pluginSettings());
        var dynamicPlugins = manager.dynamicPlugins();
        try {
            manager.mountAll(selectedPlugins, Map.of("memory", request.memory()));
            return new ProfileRuntime(manager, dynamicPlugins, events, services, scope, status, review, installer,
                    snapshot);
        } catch (Exception failure) {
            try { manager.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    public static ApplicationRuntime start(ConfigSnapshot config,
                                           Collection<? extends CodePilotPlugin> plugins) throws PluginLoadException {
        ConfigSnapshot snapshot = config == null ? ConfigSnapshot.defaults() : config;
        LOG.info(() -> "Runtime configuration: " + snapshot.redactedSummary());
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var scope = ServiceScope.global("global");
        var manager = new PluginManager(services, events, scope);
        try {
            manager.mountAll(selectPlugins(plugins, snapshot.plugins()), Map.of("runtime", snapshot));
            return new DefaultApplicationRuntime(snapshot, scope, manager, events);
        } catch (RuntimeException | PluginLoadException failure) {
            try { manager.close(); } catch (Exception ignored) { failure.addSuppressed(ignored); }
            throw failure;
        }
    }

    private static Collection<? extends CodePilotPlugin> selectPlugins(Collection<? extends CodePilotPlugin> plugins,
                                                                      Map<String, Object> settings) {
        if (plugins == null) return List.of();
        Set<String> disabled = strings(settings.get("disabled"));
        Set<String> enabled = strings(settings.get("enabled"));
        return plugins.stream().filter(plugin -> {
            String id = plugin.descriptor().id();
            return !disabled.contains(id) && (enabled.isEmpty() || enabled.contains(id));
        }).toList();
    }

    private static Set<String> strings(Object value) {
        if (value == null) return Set.of();
        if (!(value instanceof Collection<?> values)) throw new IllegalArgumentException("plugin enabled/disabled must be a list");
        return values.stream().map(String::valueOf).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static final class DefaultApplicationRuntime implements ApplicationRuntime {
        private final ConfigSnapshot config;
        private final ServiceScope scope;
        private final PluginManager plugins;
        private final RuntimeEventBus events;
        private final Map<String, SessionView> sessions = new ConcurrentHashMap<>();
        private volatile boolean closed;
        private DefaultApplicationRuntime(ConfigSnapshot config, ServiceScope scope, PluginManager plugins,
                                          RuntimeEventBus events) {
            this.config = config; this.scope = scope; this.plugins = plugins; this.events = events;
        }
        public SessionView startSession(String profileId, String agentId) {
            ensureOpen();
            String id = UUID.randomUUID().toString();
            var view = new SessionView(id, "READY", ""); sessions.put(id, view); return view;
        }
        public SessionView submit(String sessionId, String input) { return update(sessionId, "RUNNING", input == null ? "" : input); }
        public SessionView cancel(String sessionId, String reason) { return update(sessionId, "CANCELLED", reason); }
        public SessionView status(String sessionId) { ensureOpen(); return require(sessionId); }
        public ConfigSnapshot config() { return config; }
        public Map<String, com.codepilot.runtime.spi.HealthSnapshot> health() {
            var snapshot = events.healthSnapshot();
            return Map.of(snapshot.componentId(), snapshot);
        }
        public List<ApplicationRuntime.PluginView> pluginViews() {
            var descriptors = plugins.descriptors();
            return plugins.statuses().entrySet().stream().map(entry -> {
                var descriptor = descriptors.get(entry.getKey());
                return new ApplicationRuntime.PluginView(entry.getKey(),
                        descriptor == null ? "" : descriptor.version(), entry.getValue().state().name(),
                        descriptor == null ? List.of() : List.copyOf(descriptor.requires()),
                        entry.getValue().failureReason());
            }).toList();
        }
        public ServiceScope globalScope() { return scope; }
        private SessionView update(String id, String state, String message) { ensureOpen(); var next = new SessionView(id, state, message); sessions.put(id, next); return next; }
        private SessionView require(String id) { var found=sessions.get(id); if(found==null) throw new IllegalArgumentException("unknown session: "+id); return found; }
        private void ensureOpen() { if (closed) throw new IllegalStateException("runtime is closed"); }
        public void close() throws Exception { if (closed) return; closed=true; plugins.close(); sessions.clear(); }
    }
}
