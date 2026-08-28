package com.mewcode.runtime;

import com.mewcode.evolution.EvolutionStatusService;
import com.mewcode.evolution.install.SkillInstallationPlugin;
import com.mewcode.evolution.review.SkillReviewService;
import com.mewcode.llm.LlmClient;
import com.mewcode.permission.PermissionChecker;
import com.mewcode.runtime.plugin.*;
import com.mewcode.runtime.plugin.builtin.ApplicationToolsPlugin;
import com.mewcode.runtime.spi.AgentFactory;
import com.mewcode.runtime.spi.McpConnector;
import com.mewcode.runtime.spi.LlmClientFactory;

/** Resolved profile capabilities returned by the production composition root. */
public final class ProfileRuntime implements ProfileApplicationRuntime {
    private final PluginManager plugins;
    private final DynamicPluginManager dynamicPlugins;
    private final RuntimeEventBus events;
    private final ServiceRegistry services;
    private final ServiceScope scope;
    private final EvolutionStatusService evolutionStatus;
    private final SkillReviewService review;
    private final SkillInstallationPlugin installer;
    private final ConfigSnapshot config;
    private final java.util.concurrent.ConcurrentMap<String, SessionView> sessions = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<com.mewcode.agent.Agent> createdAgents = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ConcurrentMap<com.mewcode.agent.Agent, DynamicPluginManager>
            agentPluginRuntimes = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean closed;

    ProfileRuntime(PluginManager plugins, DynamicPluginManager dynamicPlugins, RuntimeEventBus events, ServiceRegistry services,
                   ServiceScope scope, EvolutionStatusService evolutionStatus,
                   SkillReviewService review, SkillInstallationPlugin installer,
                   ConfigSnapshot config) {
        this.plugins=plugins; this.dynamicPlugins=dynamicPlugins; this.events=events; this.services=services; this.scope=scope;
        this.evolutionStatus=evolutionStatus; this.review=review; this.installer=installer; this.config=config;
    }

    ProfileRuntime(PluginManager plugins, RuntimeEventBus events, ServiceRegistry services,
                   ServiceScope scope, EvolutionStatusService evolutionStatus,
                   SkillReviewService review, SkillInstallationPlugin installer,
                   ConfigSnapshot config) {
        this(plugins, plugins.dynamicPlugins(), events, services, scope,
                evolutionStatus, review, installer, config);
    }
    public RuntimeEventBus events() { return events; }
    public DynamicPluginManager dynamicPlugins() { return dynamicPlugins; }
    public ServiceScope scope() { return scope; }
    public PluginManager plugins() { return plugins; }
    public com.mewcode.memory.v2.api.MemoryService memoryV2() {
        return require(com.mewcode.memory.v2.api.MemoryService.class);
    }
    public LlmClient llm() { return require(LlmClient.class); }
    public PermissionChecker permissions() { return require(PermissionChecker.class); }
    public com.mewcode.hook.HookEngine hooks() { return require(com.mewcode.hook.HookEngine.class); }
    public com.mewcode.runtime.spi.SkillExecutionService skillExecution() {
        return require(com.mewcode.runtime.spi.SkillExecutionService.class);
    }
    public AgentFactory agents() { return require(AgentFactory.class); }
    public com.mewcode.agent.Agent createAgent(String sessionId) throws Exception {
        var agentScope = scope.child("agent-" + sessionId, ScopeType.AGENT);
        var agentPlugins = dynamicPlugins.createChild(agentScope);
        try {
            var agent = agents().create(new AgentFactory.Request(agentScope, sessionId));
            agent.setOwnedRuntime(Registration.once(agentPlugins::close));
            agentPluginRuntimes.put(agent, agentPlugins);
            createdAgents.add(agent);
            return agent;
        } catch (Exception failure) {
            try { agentPlugins.close(); }
            catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }
    public DynamicPluginManager agentDynamicPlugins(com.mewcode.agent.Agent agent) {
        var runtime = agentPluginRuntimes.get(agent);
        if (runtime == null) throw new IllegalArgumentException("agent is not owned by this Profile");
        return runtime;
    }
    public LlmClientFactory llmFactory() { return require(LlmClientFactory.class); }
    public McpConnector mcp() { return require(McpConnector.class); }
    public ApplicationToolsPlugin.Services applicationTools() { return require(ApplicationToolsPlugin.Services.class); }
    public com.mewcode.session.event.SessionEventRecorder openSession(
            String sessionId, boolean recover) throws Exception {
        return require(com.mewcode.runtime.spi.SessionFactory.class).open(sessionId, recover);
    }
    public void closeSession(String sessionId) throws Exception {
        require(com.mewcode.runtime.spi.SessionFactory.class).close(sessionId);
    }
    public EvolutionStatusService evolutionStatus() { return evolutionStatus; }
    public SkillReviewService review() { return review; }
    public SkillInstallationPlugin installer() { return installer; }
    public com.mewcode.evolution.governance.SessionDataGovernance governance() {
        return require(com.mewcode.evolution.governance.SessionDataGovernance.class);
    }
    public java.util.Map<String, PluginStatus> pluginStatuses() { return plugins.statuses(); }
    public java.util.Map<String, PluginDescriptor> pluginDescriptors() { return plugins.descriptors(); }
    public java.util.List<ApplicationRuntime.PluginView> pluginViews() {
        var descriptors = plugins.descriptors();
        return dynamicPlugins.snapshot().plugins().values().stream()
                .sorted(java.util.Comparator.comparing(DynamicPluginStatus::id))
                .map(status -> {
                    var descriptor = descriptors.get(status.id());
                    String reason = status.reasonCode() == DynamicPluginReasonCode.STATIC_ADOPTED
                            ? "" : status.reason();
                    return new ApplicationRuntime.PluginView(status.id(), status.version(),
                            status.state().name(), descriptor == null
                            ? java.util.List.of() : descriptor.requires().stream().sorted().toList(),
                            reason, status.source().name(),
                            status.offers().stream().map(ProfileRuntime::offerView).sorted().toList(),
                            status.requirements().stream().map(ProfileRuntime::requirementView).sorted().toList(),
                            status.bindings().stream().map(ProfileRuntime::bindingView).sorted().toList(),
                            status.inFlight(), status.automaticRetryAttempts(), status.nextRetryAtMillis());
                }).toList();
    }

    private static String offerView(CapabilityOffer offer) {
        return capabilityName(offer.key()) + "@" + offer.version();
    }

    private static String requirementView(CapabilityRequirement requirement) {
        String constraint = requirement.versionConstraint().isBlank()
                ? "" : requirement.versionConstraint();
        return capabilityName(requirement.key()) + constraint + "["
                + requirement.kind().name() + "]";
    }

    private static String bindingView(CapabilityBinding binding) {
        String providers = binding.providers().isEmpty() ? "" : "->" + binding.providers().stream()
                .map(provider -> provider.pluginId() + "@" + provider.pluginVersion())
                .sorted().collect(java.util.stream.Collectors.joining(","));
        return capabilityName(binding.requirement().key()) + "=" + binding.state().name() + providers;
    }

    private static String capabilityName(CapabilityKey key) {
        return key.displayName();
    }
    public java.util.List<com.mewcode.runtime.spi.CommandContribution> commandContributions() {
        var contributors = services.providers(scope, com.mewcode.runtime.spi.CommandContributor.class).values();
        var ids = new java.util.HashSet<String>();
        for (var contributor : contributors) {
            if (contributor.id() == null || contributor.id().isBlank())
                throw new IllegalStateException("command contributor id is required");
            if (!ids.add(contributor.id()))
                throw new IllegalStateException("duplicate command contributor id: " + contributor.id());
        }
        return contributors.stream()
                .sorted(java.util.Comparator.comparingInt(com.mewcode.runtime.spi.CommandContributor::order)
                        .thenComparing(com.mewcode.runtime.spi.CommandContributor::id))
                .flatMap(value -> value.commands().stream()).toList();
    }
    public SessionView startSession(String profileId, String agentId) {
        ensureOpen(); String id=java.util.UUID.randomUUID().toString();
        SessionView view=new SessionView(id,"READY",""); sessions.put(id,view); return view;
    }
    public SessionView submit(String sessionId,String input) { ensureOpen(); return update(sessionId,"RUNNING",input); }
    public SessionView cancel(String sessionId,String reason) { ensureOpen(); return update(sessionId,"CANCELLED",reason); }
    public SessionView status(String sessionId) { ensureOpen(); SessionView view=sessions.get(sessionId); if(view==null) throw new IllegalArgumentException("unknown session: "+sessionId); return view; }
    public ConfigSnapshot config() { return require(ConfigSnapshot.class); }
    public java.util.Map<String, com.mewcode.runtime.spi.HealthSnapshot> health() {
        var snapshots = new java.util.TreeMap<String, com.mewcode.runtime.spi.HealthSnapshot>();
        addHealth(snapshots, events);
        services.findSingleton(scope, com.mewcode.evolution.job.DistillationWorkerControl.class)
                .ifPresent(check -> addHealth(snapshots, check));
        services.findSingleton(scope, com.mewcode.memory.v2.MemoryWorkerRuntime.class)
                .ifPresent(check -> addHealth(snapshots, check));
        return java.util.Collections.unmodifiableMap(snapshots);
    }
    public ServiceScope globalScope() { return scope.parent() == null ? scope : scope.parent(); }
    private static void addHealth(java.util.Map<String, com.mewcode.runtime.spi.HealthSnapshot> snapshots,
                                  com.mewcode.runtime.spi.HealthCheck check) {
        var previous = snapshots.putIfAbsent(check.id(), check.healthSnapshot());
        if (previous != null) throw new IllegalStateException("duplicate health check id: " + check.id());
    }
    private SessionView update(String id,String state,String message) { if(!sessions.containsKey(id)) throw new IllegalArgumentException("unknown session: "+id); SessionView next=new SessionView(id,state,message); sessions.put(id,next); return next; }
    private void ensureOpen() { if(closed) throw new IllegalStateException("runtime is closed"); }
    private <T> T require(Class<T> type) { return services.findSingleton(scope,type).orElseThrow(() -> new IllegalStateException("runtime service missing: "+type.getName())); }
    public synchronized void close() throws Exception {
        if(closed)return; closed=true; sessions.clear();
        Exception failure = null;
        for (var agent : createdAgents) {
            try { agent.close(); }
            catch (Exception closeFailure) {
                if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
            }
        }
        createdAgents.clear();
        agentPluginRuntimes.clear();
        if (dynamicPlugins != plugins.dynamicPlugins()) {
            try { dynamicPlugins.close(); }
            catch (Exception closeFailure) {
                if (failure == null) failure = closeFailure;
                else failure.addSuppressed(closeFailure);
            }
        }
        try { plugins.close(); }
        catch (Exception closeFailure) {
            if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
        }
        if (failure != null) throw failure;
    }
}
