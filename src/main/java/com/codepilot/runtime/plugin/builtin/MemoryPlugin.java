package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.ProviderConfig;
import com.codepilot.runtime.ConfigSnapshot;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.llm.LlmClient;
import com.codepilot.memory.v2.*;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.context.MemoryContextService;
import com.codepilot.memory.v2.extraction.*;
import com.codepilot.memory.v2.governance.ManagementAuditStore;
import com.codepilot.memory.v2.governance.ProjectIdentityResolver;
import com.codepilot.memory.v2.governance.SessionTombstoneStore;
import com.codepilot.memory.v2.governance.LowSensitivityAuditQueryService;
import com.codepilot.memory.v2.job.*;
import com.codepilot.memory.v2.outbox.PersistentSkillOutbox;
import com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery;
import com.codepilot.memory.v2.outbox.SkillOutboxRuntime;
import com.codepilot.memory.v2.maintenance.LifecyclePolicy;
import com.codepilot.memory.v2.maintenance.MemoryMaintenanceService;
import com.codepilot.memory.v2.retrieval.LexicalMemoryRetriever;
import com.codepilot.memory.v2.retrieval.ConservativeTokenEstimator;
import com.codepilot.memory.v2.retrieval.ExactTokenCounter;
import com.codepilot.memory.v2.retrieval.ModelRerankProvider;
import com.codepilot.memory.v2.retrieval.PersistentLexicalIndex;
import com.codepilot.memory.v2.retrieval.ProviderTokenEstimator;
import com.codepilot.memory.v2.retrieval.TokenEstimator;
import com.codepilot.memory.v2.retrieval.VectorRecallProvider;
import com.codepilot.memory.v2.maintenance.MemoryHealthService;
import com.codepilot.memory.v2.maintenance.MemoryOperationalMetrics;
import com.codepilot.memory.v2.maintenance.MaintenanceStateStore;
import com.codepilot.memory.v2.store.JsonlMemoryStore;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.TurnContextContributor;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEnded;
import com.codepilot.session.event.SessionEvent;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;

/** Profile-scoped composition root for Memory V2. */
public final class MemoryPlugin implements CodePilotPlugin {
    private final Path workDir;
    private final ProviderConfig provider;
    private final ProcedureCandidateDelivery skillDelivery;

    public MemoryPlugin(String workDir) { this(Path.of(workDir), null, null); }
    public MemoryPlugin(Path workDir, ProviderConfig provider) {
        this(workDir, provider, null);
    }
    public MemoryPlugin(Path workDir, ProviderConfig provider,
                        ProcedureCandidateDelivery skillDelivery) {
        this.workDir = java.util.Objects.requireNonNull(workDir, "workDir").toAbsolutePath().normalize();
        this.provider = provider;
        this.skillDelivery = skillDelivery;
    }

    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("memory", "2.0.0", Set.of(), Set.of(),
                Set.of(ScopeType.PROFILE), MemoryConfig.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(CapabilityKey.of(MemoryService.class), "2.0.0", true),
                        new CapabilityOffer(CapabilityKey.of(MemoryRuntimeIdentity.class), "2.0.0", true),
                        new CapabilityOffer(new CapabilityKey(TurnContextContributor.class, "memory"), "2.0.0", false),
                        new CapabilityOffer(new CapabilityKey(com.codepilot.runtime.spi.ToolContributor.class, "memory-v2"), "2.0.0", false)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(ConfigSnapshot.class)),
                        CapabilityRequirement.required(CapabilityKey.of(com.codepilot.runtime.spi.SessionFactory.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(WorkingMemoryReader.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(LlmClient.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(MemoryEncryptionProvider.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(ExactTokenCounter.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(VectorRecallProvider.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(ModelRerankProvider.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(
                                ProcedureCandidateDelivery.class)),
                        CapabilityRequirement.optional(CapabilityKey.of(
                                com.codepilot.evolution.governance.SessionDataGovernance.class)))));
    }

    @Override public CapabilityManifest capabilities(Object rawConfig) {
        CapabilityManifest manifest = capabilities();
        if (!(rawConfig instanceof MemoryConfig config) || config.enabled()) return manifest;
        Set<CapabilityOffer> offers = manifest.offers().stream()
                .filter(offer -> offer.key().contract() != TurnContextContributor.class)
                .filter(offer -> offer.key().contract()
                        != com.codepilot.runtime.spi.ToolContributor.class)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new CapabilityManifest(offers, manifest.requirements());
    }

    @Override public Registration mount(PluginContext context) throws Exception {
        var owned = new CompositeRegistration();
        try {
            return mountOwned(context, owned);
        } catch (Exception failure) {
            try { owned.close(); }
            catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private Registration mountOwned(PluginContext context, CompositeRegistration owned) throws Exception {
        MemoryConfig config = context.config(MemoryConfig.class).orElse(MemoryConfig.defaults());
        String profileId = scopeId(context.scope(), "profile-");
        MemoryEncryptionProvider encryption = config.encryptedSensitiveMemoryEnabled()
                ? context.findSingleton(MemoryEncryptionProvider.class).orElseThrow(() ->
                new IllegalStateException("encrypted sensitive memory requires MemoryEncryptionProvider"))
                : null;

        Path userRoot = userMemoryRoot().resolve("profiles").resolve(profileId).resolve("user");
        Path runtimeRoot = userRoot.resolve("runtime");
        var tombstones = new SessionTombstoneStore(runtimeRoot);
        String userScope = "profile:" + profileId + ":user";
        var scopeStores = new LinkedHashMap<String, JsonlMemoryStore>();
        var writableScopes = new java.util.EnumMap<MemoryScope, String>(MemoryScope.class);
        var audits = new LinkedHashMap<String, ManagementAuditStore>();
        var userStore = new JsonlMemoryStore(userRoot, userScope,
                Duration.ofSeconds(5), encryption, tombstones);
        owned.add(Registration.once(userStore::close));
        scopeStores.put(userScope, userStore);
        writableScopes.put(MemoryScope.USER, userScope);
        audits.put(userScope, new ManagementAuditStore(userRoot));

        var projectResolution = new ProjectIdentityResolver().tryResolve(
                workDir, config.worktreeMemoryIsolation());
        Path projectDirectory = workDir.resolve(".codepilot/memory/v2/unavailable");
        String projectId = "";
        String projectScopeKey = "";
        if (projectResolution.writable()) {
            var identity = projectResolution.identity();
            projectId = identity.projectId();
            String projectScope = identity.scopeKey(profileId);
            projectScopeKey = projectScope;
            projectDirectory = identity.projectStateRoot().resolve(".codepilot/memory/v2/profiles")
                    .resolve(profileId).resolve("project");
            var projectStore = new JsonlMemoryStore(projectDirectory, projectScope,
                    Duration.ofSeconds(5), encryption, tombstones);
            owned.add(Registration.once(projectStore::close));
            scopeStores.put(projectScope, projectStore);
            writableScopes.put(MemoryScope.PROJECT, projectScope);
            audits.put(projectScope, new ManagementAuditStore(projectDirectory));
        }

        var stores = new ScopedMemoryStore(scopeStores);
        WorkingMemoryReader workingMemory = context.findSingleton(WorkingMemoryReader.class)
                .orElse(WorkingMemoryReader.empty());
        PersistentLexicalIndex lexicalIndex = null;
        if (config.enabled()) {
            lexicalIndex = new PersistentLexicalIndex(runtimeRoot.resolve("index"), encryption);
            PersistentLexicalIndex ownedIndex = lexicalIndex;
            owned.add(Registration.once(ownedIndex::close));
            context.registerSingleton(PersistentLexicalIndex.class, lexicalIndex);
            try {
                if (!lexicalIndex.matchesProjection(stores.allCurrent())) {
                    lexicalIndex.rebuild(stores, Duration.ofSeconds(30));
                }
            } catch (Exception ignored) {
                // Retrieval remains available through the in-memory lexical fallback; health exposes the lag.
            }
        }
        TokenEstimator tokenEstimator = context.findSingleton(ExactTokenCounter.class)
                .<TokenEstimator>map(ProviderTokenEstimator::new)
                .orElseGet(ConservativeTokenEstimator::new);
        VectorRecallProvider vectorProvider = config.retrievalMode() == MemoryConfig.RetrievalMode.HYBRID
                ? context.findSingleton(VectorRecallProvider.class).orElse(null) : null;
        ModelRerankProvider modelReranker = null;
        Duration modelRerankDeadline = null;
        if (config.modelRerankEnabled()) {
            modelReranker = context.findSingleton(ModelRerankProvider.class).orElseThrow(() ->
                    new IllegalStateException("model reranking requires ModelRerankProvider"));
            modelRerankDeadline = config.recallDeadline().dividedBy(2);
            if (modelRerankDeadline.isZero()) modelRerankDeadline = Duration.ofNanos(1);
        }
        var contextService = new MemoryContextService(new LexicalMemoryRetriever(stores,
                java.time.Clock.systemUTC(), new com.codepilot.memory.v2.retrieval.DeterministicTokenizer(),
                tokenEstimator, vectorProvider, lexicalIndex, modelReranker, modelRerankDeadline,
                encryption != null), workingMemory);
        var service = new DefaultMemoryService(config, stores, contextService, writableScopes, audits,
                encryption != null);
        context.registerSingleton(MemoryService.class, service);
        context.registerSingleton(ScopedMemoryStore.class, stores);
        context.registerSingleton(SessionTombstoneStore.class, tombstones);
        context.registerSingleton(MemoryRuntimeIdentity.class,
                new MemoryRuntimeIdentity(profileId, projectId, userScope, projectScopeKey));
        MemoryGovernanceService memoryGovernance = null;
        MemoryOperationalMetrics operationalMetrics = new MemoryOperationalMetrics(256);
        context.registerSingleton(MemoryOperationalMetrics.class, operationalMetrics);
        if (config.enabled()) {
            context.registerProvider(TurnContextContributor.class, "memory",
                    new MemoryTurnContextContributor(service, operationalMetrics));
            subscribeUsage(context, service);
            context.findSingleton(com.codepilot.runtime.spi.SessionFactory.class).ifPresent(sessions ->
                    context.registerProvider(com.codepilot.runtime.spi.ToolContributor.class, "memory-v2",
                            new MemoryToolContributor(service, sessions, writableScopes)));
        }

        if (config.enabled()) {
            var jobs = new MemoryExtractionJobStore(runtimeRoot.resolve("jobs.jsonl"));
            var outbox = new PersistentSkillOutbox(runtimeRoot.resolve("skill-outbox.jsonl"));
            context.registerSingleton(MemoryExtractionJobStore.class, jobs);
            context.registerSingleton(PersistentSkillOutbox.class, outbox);
            ProcedureCandidateDelivery delivery = context.findSingleton(
                    ProcedureCandidateDelivery.class).orElse(skillDelivery);
            if (delivery != null && delivery.deliveryEnabled()) {
                var outboxRuntime = new SkillOutboxRuntime(outbox, delivery,
                        Duration.ofMinutes(2), config.retryBackoff(), Duration.ofSeconds(5));
                context.registerSingleton(SkillOutboxRuntime.class, outboxRuntime);
                owned.add(Registration.once(outboxRuntime::close));
                outboxRuntime.start();
            }
            memoryGovernance = new MemoryGovernanceService(stores, tombstones, jobs, outbox);
            context.registerSingleton(MemoryGovernanceService.class, memoryGovernance);
            var maintenanceState = new MaintenanceStateStore(runtimeRoot);
            context.registerSingleton(MaintenanceStateStore.class, maintenanceState);
            MemoryGovernanceService deletionTarget = memoryGovernance;
            context.findSingleton(com.codepilot.evolution.governance.SessionDataGovernance.class)
                    .ifPresent(governance -> {
                        AutoCloseable listener = governance.registerDeletionListener(
                                (sessionId, actor, reason) -> deletionTarget.deleteSession(
                                        sessionId, actor, reason, true));
                        owned.add(Registration.once(listener::close));
                    });

            if (config.autoCapture()) {
            LlmClient client = context.findSingleton(LlmClient.class).orElseThrow(() ->
                    new IllegalStateException("memory autoCapture requires llm-provider"));

            SessionTombstoneChecker checker = tombstones::contains;
            AtomicLong commitSequence = new AtomicLong(System.currentTimeMillis());
            SessionCommitGate gate = (sessionId, append) -> {
                if (tombstones.contains(sessionId)) throw new SessionDeletedException();
                long sequence = commitSequence.incrementAndGet();
                append.append(sequence);
                if (tombstones.contains(sessionId)) throw new SessionDeletedException();
                return sequence;
            };
            var sink = new MemoryCandidateSink(stores, writableScopes, tombstones, outbox,
                    config.maxRetries());
            boolean automaticLearningOptedOut = context.findSingleton(com.codepilot.runtime.ConfigSnapshot.class)
                    .map(snapshot -> snapshot.skillEvolution().optedOut()).orElse(false);
            AdmissionContextResolver admission = candidate -> {
                var proposed = candidate.candidate();
                boolean sensitive = com.codepilot.security.SensitiveText.redact(
                        proposed.title() + "\n" + proposed.atomicClaim()).hitCount() > 0;
                boolean explicitProjectClaim = candidate.hasUserEvidence()
                        && proposed.proposedScope() == MemoryScope.PROJECT
                        && (proposed.proposedType() == MemoryType.CONSTRAINT
                        || proposed.proposedType() == MemoryType.FEEDBACK);
                return new AdmissionContext(sensitive ? Sensitivity.SENSITIVE : Sensitivity.INTERNAL,
                        encryption != null, false, explicitProjectClaim,
                        proposed.proposedScope() == MemoryScope.USER,
                        false, false, config.autoActivateProjectDecisions(), automaticLearningOptedOut);
            };
            var worker = new MemoryExtractionWorker(jobs, checker,
                    new SessionTrajectoryLoader(workDir.toString()), new LlmMemoryExtractor(client),
                    new CandidateJsonParser(), new CandidateValidator(), new MemoryAdmissionPolicy(),
                    admission, sink, gate, Duration.ofMinutes(2), config.retryBackoff());
            var metadata = new ExtractionJobMetadata("memory-admission-v1",
                    LlmMemoryExtractor.PROMPT_VERSION, CandidateBatch.CURRENT_SCHEMA_VERSION,
                    LlmMemoryExtractor.EXTRACTOR_VERSION,
                    provider == null || provider.getModel() == null ? "" : provider.getModel(),
                    SecretRedactor.RULE_VERSION);
            var workerRuntime = new MemoryWorkerRuntime(jobs, worker, metadata, config.maxRetries(),
                    config.retryBackoff(), config.workerCount(), context.events());
            context.registerSingleton(MemoryWorkerRuntime.class, workerRuntime);
            context.subscribe(SessionEnded.class, ended -> {
                try { workerRuntime.enqueue(ended); }
                catch (Exception failure) { throw new IllegalStateException("cannot enqueue memory extraction", failure); }
            });
            owned.add(Registration.once(workerRuntime::close));
            workerRuntime.start();
            }
        }
        var migrator = new LegacyMemoryMigrator(service, writableScopes,
                userMemoryRoot().getParent(), workDir.resolve(".codepilot/memory"),
                runtimeRoot.resolve("migration-receipts.jsonl"));
        context.registerSingleton(LegacyMemoryMigrator.class, migrator);
        var health = new MemoryHealthService(stores,
                context.findSingleton(MemoryExtractionJobStore.class).orElse(null),
                context.findSingleton(PersistentSkillOutbox.class).orElse(null), operationalMetrics,
                () -> context.findSingleton(MemoryWorkerRuntime.class)
                        .map(worker -> new MemoryHealthService.WorkerProbe(true, !worker.isClosed(), null))
                        .orElse(MemoryHealthService.WorkerProbe.disabled()), config.enabled(), lexicalIndex);
        var auditQuery = new LowSensitivityAuditQueryService(java.util.List.copyOf(audits.values()));
        context.registerSingleton(MemoryHealthService.class, health);
        context.registerSingleton(LowSensitivityAuditQueryService.class, auditQuery);
        MemoryMaintenanceService maintenance = null;
        if (config.enabled()) {
            maintenance = new MemoryMaintenanceService(stores,
                    LifecyclePolicy.defaults(Duration.ofDays(config.episodeRetentionDays())),
                    java.time.Clock.systemUTC(),
                    context.findSingleton(MaintenanceStateStore.class).orElse(null));
            context.registerSingleton(MemoryMaintenanceService.class, maintenance);
        }
        context.registerProvider(com.codepilot.runtime.spi.CommandContributor.class, "memory-v2",
                new MemoryCommandContributor(service, stores, memoryGovernance, migrator,
                        maintenance, lexicalIndex, health, auditQuery));
        return owned;
    }

    private static void subscribeUsage(PluginContext context, MemoryService service) {
        var injectedBySession = new ConcurrentHashMap<String, Set<UUID>>();
        context.subscribe(SessionEvent.class, event -> {
            try {
                if (EventTypes.CONTEXT_INJECTED.equals(event.type())
                        && "memory-v2".equals(event.data().path("source").asText())) {
                    var ids = new LinkedHashSet<UUID>();
                    event.data().path("memory_ids").forEach(value -> {
                        try { ids.add(UUID.fromString(value.asText())); }
                        catch (IllegalArgumentException ignored) { }
                    });
                    if (ids.isEmpty()) return;
                    injectedBySession.compute(event.sessionId(), (ignored, existing) -> {
                        var accumulated = new LinkedHashSet<UUID>();
                        if (existing != null) accumulated.addAll(existing);
                        accumulated.addAll(ids);
                        return Set.copyOf(accumulated);
                    });
                    service.feedback(new MemoryService.RecallFeedback(event.sessionId() + ":" + event.seq(),
                            event.sessionId(), ids, MemoryService.FeedbackKind.USED));
                    return;
                }
                if (EventTypes.SESSION_ENDED.equals(event.type())) {
                    Set<UUID> ids = injectedBySession.remove(event.sessionId());
                    if (ids == null || ids.isEmpty()
                            || !"completed".equals(event.data().path("status").asText())) return;
                    service.feedback(new MemoryService.RecallFeedback(event.sessionId() + ":" + event.seq(),
                            event.sessionId(), ids, MemoryService.FeedbackKind.CO_OCCURRED));
                }
            } catch (Exception failure) {
                throw new IllegalStateException("cannot persist memory observation", failure);
            }
        });
    }

    private Path userMemoryRoot() {
        String configured = System.getProperty("codepilot.memory.userRoot");
        return configured == null || configured.isBlank()
                ? Path.of(System.getProperty("user.home"), ".codepilot", "memory", "v2")
                : Path.of(configured).toAbsolutePath().normalize();
    }

    private static String scopeId(ServiceScope scope, String prefix) {
        String value = scope.id();
        return value.startsWith(prefix) ? value.substring(prefix.length()) : value;
    }
}
