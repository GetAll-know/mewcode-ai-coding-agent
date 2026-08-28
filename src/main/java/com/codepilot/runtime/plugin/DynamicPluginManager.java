package com.codepilot.runtime.plugin;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.IdentityHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.time.Duration;

/**
 * Capability-driven runtime for trusted plugin instances.
 *
 * This manager is intentionally separate from the legacy startup manager. It can
 * be introduced behind a runtime flag without changing existing application behavior.
 */
public final class DynamicPluginManager implements DynamicPluginRuntime, PluginCatalog {
    private static final int MAX_REQUEST_HISTORY = 1_024;
    private static final int MAX_MANAGEMENT_AUDIT_HISTORY = 1_024;
    private static final int MAX_PENDING_MANAGEMENT_OPERATIONS = 1_024;
    private static final java.util.concurrent.atomic.AtomicInteger RETRY_THREAD_SEQUENCE =
            new java.util.concurrent.atomic.AtomicInteger();
    private final ServiceRegistry services;
    private final RuntimeEventBus events;
    private final ServiceScope scope;
    private final DynamicPluginSecurityPolicy securityPolicy;
    private final DynamicPluginManagementAuthorizer managementAuthorizer;
    private final DynamicPluginRuntimeConfig runtimeConfig;
    private final DynamicPluginRetryPolicy retryPolicy;
    private final DynamicPluginManager parent;
    private final Set<DynamicPluginManager> children = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private CapabilityRegistry inheritedCapabilities = new CapabilityRegistry(0, Map.of());
    private final ScheduledThreadPoolExecutor retryExecutor;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<String, RequestResult> requests = new LinkedHashMap<>();
    private final List<String> activationOrder = new ArrayList<>();
    private final ArrayDeque<QueuedManagementOperation> pendingManagementOperations =
            new ArrayDeque<>();
    private final ArrayDeque<DynamicPluginManagementAudit> managementAudit = new ArrayDeque<>();
    private long reconciliationVersion;
    private long capabilitySnapshotVersion;
    private CapabilityRegistry cachedCapabilities;
    private long activationSequence;
    private long reconciliationCount;
    private long reconciliationActions;
    private long lastReconciliationNanos;
    private long maxReconciliationNanos;
    private long quiesceCount;
    private long totalQuiesceNanos;
    private long quiesceTimeouts;
    private long automaticRetryAttempts;
    private long automaticRetrySuccesses;
    private long automaticRetryExhausted;
    private long queuedManagementOperations;
    private long queuedManagementFailures;
    private final long quiesceTimeoutNanos;
    private boolean closed;
    private boolean reconciling;
    private boolean stable = true;
    private boolean deliveringRuntimeEvent;
    private int managementDepth;

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope) {
        this(services, events, scope, DynamicPluginSecurityPolicy.defaults(),
                DynamicPluginRuntimeConfig.defaults());
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                Duration quiesceTimeout) {
        this(services, events, scope, DynamicPluginSecurityPolicy.defaults(),
                runtimeConfig(quiesceTimeout, DynamicPluginRetryPolicy.defaults()));
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                Duration quiesceTimeout,
                                DynamicPluginSecurityPolicy securityPolicy) {
        this(services, events, scope, securityPolicy,
                runtimeConfig(quiesceTimeout, DynamicPluginRetryPolicy.defaults()));
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                Duration quiesceTimeout,
                                DynamicPluginRetryPolicy retryPolicy) {
        this(services, events, scope, DynamicPluginSecurityPolicy.defaults(),
                runtimeConfig(quiesceTimeout, retryPolicy));
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                Duration quiesceTimeout,
                                DynamicPluginSecurityPolicy securityPolicy,
                                DynamicPluginRetryPolicy retryPolicy) {
        this(services, events, scope, securityPolicy, runtimeConfig(quiesceTimeout, retryPolicy));
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                DynamicPluginRuntimeConfig runtimeConfig) {
        this(services, events, scope, DynamicPluginSecurityPolicy.defaults(), runtimeConfig);
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                DynamicPluginSecurityPolicy securityPolicy,
                                DynamicPluginRuntimeConfig runtimeConfig) {
        this(services, events, scope, securityPolicy, runtimeConfig,
                DynamicPluginManagementAuthorizer.hostOnly());
    }

    public DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                DynamicPluginSecurityPolicy securityPolicy,
                                DynamicPluginRuntimeConfig runtimeConfig,
                                DynamicPluginManagementAuthorizer managementAuthorizer) {
        this(services, events, scope, securityPolicy, runtimeConfig, managementAuthorizer, null);
    }

    private DynamicPluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                                 DynamicPluginSecurityPolicy securityPolicy,
                                 DynamicPluginRuntimeConfig runtimeConfig,
                                 DynamicPluginManagementAuthorizer managementAuthorizer,
                                 DynamicPluginManager parent) {
        this.services = Objects.requireNonNull(services, "services");
        this.events = Objects.requireNonNull(events, "events");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.securityPolicy = Objects.requireNonNull(securityPolicy, "security policy");
        this.managementAuthorizer = Objects.requireNonNull(
                managementAuthorizer, "management authorizer");
        this.runtimeConfig = Objects.requireNonNull(runtimeConfig, "runtime config");
        this.retryPolicy = runtimeConfig.retryPolicy();
        this.quiesceTimeoutNanos = runtimeConfig.quiesceTimeout().toNanos();
        this.parent = parent;
        if (parent != null) {
            inheritedCapabilities = parent.registerChild(this, scope);
            capabilitySnapshotVersion = inheritedCapabilities.snapshotVersion();
        }
        this.retryExecutor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable,
                    "dynamic-plugin-retry-" + RETRY_THREAD_SEQUENCE.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.retryExecutor.setRemoveOnCancelPolicy(true);
        this.retryExecutor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    /** Creates an independently managed child scope backed by this manager's capability directory. */
    public synchronized DynamicPluginManager createChild(ServiceScope childScope) {
        ensureOpen();
        Objects.requireNonNull(childScope, "child scope");
        if (childScope.equals(scope) || !isVisible(scope, childScope)) {
            throw new IllegalArgumentException("child scope must descend from " + scope.id());
        }
        return new DynamicPluginManager(services, events, childScope, securityPolicy,
                runtimeConfig, managementAuthorizer, this);
    }

    private synchronized CapabilityRegistry registerChild(DynamicPluginManager child,
                                                          ServiceScope childScope) {
        ensureOpen();
        if (!isVisible(scope, childScope) || scope.equals(childScope)) {
            throw new IllegalArgumentException("child scope must descend from " + scope.id());
        }
        children.add(child);
        return capabilities();
    }

    private void unregisterChild(DynamicPluginManager child) {
        children.remove(child);
    }

    private static DynamicPluginRuntimeConfig runtimeConfig(
            Duration quiesceTimeout, DynamicPluginRetryPolicy retryPolicy) {
        return new DynamicPluginRuntimeConfig(true, quiesceTimeout, 1_024, Map.of(), retryPolicy);
    }

    /** Adds a trusted instance; unmet required capabilities leave it in WAITING. */
    public synchronized DynamicPluginStatus attach(CodePilotPlugin plugin, Object config)
            throws Exception {
        return attach((String) null, plugin, config);
    }

    @Override
    public synchronized DynamicPluginStatus attach(String requestId, CodePilotPlugin plugin, Object config)
            throws Exception {
        Objects.requireNonNull(plugin, "plugin");
        PluginDescriptor descriptor = Objects.requireNonNull(plugin.descriptor(), "plugin descriptor");
        return attachManaged(DynamicPluginManagementRequest.trustedHost(
                requestId, descriptor.id()), requestId, plugin, descriptor, config);
    }

    @Override
    public synchronized DynamicPluginStatus attach(DynamicPluginManagementRequest request,
                                                   CodePilotPlugin plugin, Object config)
            throws Exception {
        Objects.requireNonNull(request, "management request");
        Objects.requireNonNull(plugin, "plugin");
        PluginDescriptor descriptor = Objects.requireNonNull(plugin.descriptor(), "plugin descriptor");
        return attachManaged(request, request.requestId(), plugin, descriptor, config);
    }

    private DynamicPluginStatus attachManaged(DynamicPluginManagementRequest managementRequest,
                                              String requestId, CodePilotPlugin plugin,
                                              PluginDescriptor descriptor, Object config)
            throws Exception {
        ensureOpen();
        ensureDynamicOperationsEnabled();
        CapabilityManifest manifest = Objects.requireNonNull(plugin.capabilities(config), "capability manifest");
        String id = descriptor.id();
        validateDefinition(id, descriptor, manifest, config);
        Entry provisional = new Entry(plugin, descriptor, manifest, config,
                DynamicPluginSource.HOST_INSTANCE);
        return executeAuthorizedManagement(managementRequest,
                DynamicPluginManagementOperation.ATTACH, "attach", id,
                () -> attachNow(requestId, plugin, descriptor, manifest, config),
                () -> status(provisional));
    }

    private DynamicPluginStatus attachNow(String requestId, CodePilotPlugin plugin,
                                          PluginDescriptor descriptor,
                                          CapabilityManifest manifest, Object config) throws Exception {
        String id = descriptor.id();
        DynamicPluginStatus cached = cached(requestId, "attach:" + id);
        if (cached != null) return cached;
        if (entries.containsKey(id)) throw new PluginLoadException("duplicate dynamic plugin id '" + id + "'");
        Entry entry = new Entry(plugin, descriptor, manifest, config,
                DynamicPluginSource.HOST_INSTANCE);
        entries.put(id, entry);
        setState(entry, DynamicPluginState.DISCOVERED, "");
        try {
            reconcile();
        } catch (Exception failure) {
            boolean retainedForRetry = handleRetryableFailure(entry, failure);
            if (!entry.cleanupFailed && !retainedForRetry
                    && !(failure instanceof ReconciliationLimitException)) {
                entries.remove(id);
            }
            throw failure;
        }
        DynamicPluginStatus result = status(entry);
        remember(requestId, "attach:" + id, result);
        return result;
    }

    /** Mounts the validated startup batch through the same coordinator used for dynamic changes. */
    synchronized List<DynamicPluginStatus> mountInitial(List<InitialPlugin> plugins)
            throws Exception {
        ensureOpen();
        Objects.requireNonNull(plugins, "initial plugins");
        if (!entries.isEmpty()) {
            throw new IllegalStateException("initial plugins are already mounted");
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (InitialPlugin initial : plugins) {
            Objects.requireNonNull(initial, "initial plugin");
            String id = initial.descriptor().id();
            if (!ids.add(id)) {
                throw new PluginLoadException("duplicate initial plugin id '" + id + "'");
            }
            validateDefinition(id, initial.descriptor(), initial.manifest(), initial.config(), true);
        }
        for (InitialPlugin initial : plugins) {
            Entry entry = new Entry(initial.plugin(), initial.descriptor(), initial.manifest(),
                    initial.config(), DynamicPluginSource.STATIC_RUNTIME, false);
            entries.put(initial.descriptor().id(), entry);
            setState(entry, DynamicPluginState.DISCOVERED, "");
        }
        reconcile();
        return plugins.stream().map(initial -> status(entries.get(initial.descriptor().id())))
                .toList();
    }

    /** Registers capabilities of an already-mounted legacy plugin without owning its lifecycle. */
    public synchronized DynamicPluginStatus adoptStatic(CodePilotPlugin plugin) {
        ensureOpen();
        Objects.requireNonNull(plugin, "plugin");
        PluginDescriptor descriptor = Objects.requireNonNull(plugin.descriptor(), "plugin descriptor");
        CapabilityManifest manifest = Objects.requireNonNull(
                plugin.capabilities(), "capability manifest");
        Entry provisional = new Entry(plugin, descriptor, manifest, null,
                DynamicPluginSource.STATIC_RUNTIME, true);
        try {
            return executeManagement("adopt-static", descriptor.id(),
                    () -> adoptStaticNow(plugin, descriptor, manifest),
                    () -> status(provisional));
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("failed to adopt static plugin '"
                    + descriptor.id() + "'", failure);
        }
    }

    private DynamicPluginStatus adoptStaticNow(CodePilotPlugin plugin,
                                               PluginDescriptor descriptor,
                                               CapabilityManifest manifest) {
        if (entries.containsKey(descriptor.id())) {
            throw new IllegalArgumentException("duplicate dynamic plugin id '" + descriptor.id() + "'");
        }
        Entry entry = new Entry(plugin, descriptor, manifest, null,
                DynamicPluginSource.STATIC_RUNTIME, true);
        entries.put(descriptor.id(), entry);
        entry.activationGeneration = ++activationSequence;
        setState(entry, DynamicPluginState.ACTIVE, "static-plugin");
        refreshExternalBindingBaselines();
        publishCapabilities(entry, true);
        return status(entry);
    }

    private void refreshExternalBindingBaselines() {
        for (Entry current : entries.values()) {
            if (!current.external || current.state != DynamicPluginState.ACTIVE) continue;
            current.requiredBindings = requiredBindings(current);
            current.optionalBindings = optionalBindings(current);
        }
    }

    public synchronized DynamicPluginStatus retry(String pluginId) throws Exception {
        return retry((String) null, pluginId);
    }

    @Override
    public synchronized DynamicPluginStatus retry(String requestId, String pluginId) throws Exception {
        return retryManaged(DynamicPluginManagementRequest.trustedHost(requestId, pluginId),
                requestId, pluginId);
    }

    @Override
    public synchronized DynamicPluginStatus retry(DynamicPluginManagementRequest request,
                                                  String pluginId) throws Exception {
        Objects.requireNonNull(request, "management request");
        return retryManaged(request, request.requestId(), pluginId);
    }

    private DynamicPluginStatus retryManaged(DynamicPluginManagementRequest managementRequest,
                                             String requestId, String pluginId) throws Exception {
        ensureOpen();
        ensureDynamicOperationsEnabled();
        return executeAuthorizedManagement(managementRequest,
                DynamicPluginManagementOperation.RETRY, "retry", pluginId,
                () -> retryNow(requestId, pluginId),
                () -> status(requireEntry(pluginId)));
    }

    private DynamicPluginStatus retryNow(String requestId, String pluginId) throws Exception {
        DynamicPluginStatus cached = cached(requestId, "retry:" + pluginId);
        if (cached != null) return cached;
        Entry entry = requireEntry(pluginId);
        rejectCleanupFailed(entry, "retry");
        if (entry.state != DynamicPluginState.FAILED && entry.state != DynamicPluginState.WAITING) {
            DynamicPluginStatus result = status(entry);
            remember(requestId, "retry:" + pluginId, result);
            return result;
        }
        cancelAutomaticRetry(entry);
        resetRetryWindow(entry);
        if (entry.state == DynamicPluginState.FAILED && entry.registration != null) {
            entry.trigger = DynamicPluginTrigger.RETRY;
            deactivate(entry, "retry-cleanup");
        }
        if (entry.state == DynamicPluginState.FAILED) {
            entry.trigger = DynamicPluginTrigger.RETRY;
            setState(entry, DynamicPluginState.DISCOVERED, "retry");
        }
        try {
            reconcile();
        } catch (Exception failure) {
            handleRetryableFailure(entry, failure);
            throw failure;
        }
        DynamicPluginStatus result = status(entry);
        remember(requestId, "retry:" + pluginId, result);
        return result;
    }

    public <T> CapabilityRef<T> ref(CapabilityKey key) {
        return new CapabilityRef<>(this, key);
    }

    public synchronized DynamicPluginStatus detach(String pluginId, DetachMode mode) throws Exception {
        return detach((String) null, pluginId, mode);
    }

    @Override
    public synchronized DynamicPluginStatus detach(String requestId, String pluginId, DetachMode mode) throws Exception {
        return detachManaged(DynamicPluginManagementRequest.trustedHost(requestId, pluginId),
                requestId, pluginId, mode);
    }

    @Override
    public synchronized DynamicPluginStatus detach(DynamicPluginManagementRequest request,
                                                   String pluginId, DetachMode mode) throws Exception {
        Objects.requireNonNull(request, "management request");
        return detachManaged(request, request.requestId(), pluginId, mode);
    }

    private DynamicPluginStatus detachManaged(DynamicPluginManagementRequest managementRequest,
                                              String requestId, String pluginId,
                                              DetachMode mode) throws Exception {
        ensureOpen();
        ensureDynamicOperationsEnabled();
        Objects.requireNonNull(mode, "mode");
        return executeAuthorizedManagement(managementRequest,
                DynamicPluginManagementOperation.DETACH, "detach", pluginId,
                () -> detachNow(requestId, pluginId, mode),
                () -> status(requireEntry(pluginId)));
    }

    private DynamicPluginStatus detachNow(String requestId, String pluginId, DetachMode mode) throws Exception {
        DynamicPluginStatus cached = cached(requestId, "detach:" + pluginId + ":" + mode);
        if (cached != null) return cached;
        Entry target = requireEntry(pluginId);
        if (target.external) {
            throw new PluginLoadException("static plugin cannot be detached by dynamic manager: " + pluginId);
        }
        if (mode == DetachMode.FORCE_ISOLATE) {
            if (!target.cleanupFailed) {
                throw new PluginLoadException("force isolation is only allowed after cleanup failure: "
                        + pluginId);
            }
            target.trigger = DynamicPluginTrigger.FORCE_ISOLATION;
            cancelAutomaticRetry(target);
            entries.remove(pluginId);
            activationOrder.remove(pluginId);
            setState(target, DynamicPluginState.REMOVED, "forced-isolation");
            reconcile();
            DynamicPluginStatus result = status(target);
            remember(requestId, "detach:" + pluginId + ":" + mode, result);
            return result;
        }
        rejectCleanupFailed(target, "detach");
        List<Entry> dependents = activeDependentsOf(target);
        rejectStaticDependents(target, dependents, "detach");
        DescendantImpact descendantImpact = descendantImpact(target);
        if (!descendantImpact.staticConsumers().isEmpty()) {
            throw new PluginLoadException("cannot detach dynamic plugin '" + pluginId
                    + "'; static descendant consumers hold its capabilities: "
                    + descendantImpact.staticConsumers());
        }
        List<String> blocking = new ArrayList<>(dependents.stream()
                .filter(dependent -> !canRebindWithout(dependent, target))
                .map(dependent -> dependent.descriptor.id()).toList());
        blocking.addAll(descendantImpact.blockingConsumers());
        if (mode == DetachMode.REJECT_IF_REQUIRED && !blocking.isEmpty()) {
            throw new PluginLoadException("cannot detach '" + pluginId
                    + "'; active consumers require its capabilities: "
                    + blocking);
        }
        if (mode == DetachMode.CASCADE || blocking.isEmpty()) {
            for (Entry dependent : reverseActivation(dependents)) {
                dependent.trigger = DynamicPluginTrigger.DETACH;
                deactivate(dependent, "provider-detached");
            }
        }
        target.trigger = DynamicPluginTrigger.DETACH;
        if (target.registration != null) deactivate(target, "detached");
        cancelAutomaticRetry(target);
        entries.remove(pluginId);
        setState(target, DynamicPluginState.REMOVED, "detached");
        reconcile();
        DynamicPluginStatus result = status(target);
        remember(requestId, "detach:" + pluginId + ":" + mode, result);
        return result;
    }

    @Override
    public synchronized DynamicPluginStatus replace(String pluginId, CodePilotPlugin replacement,
                                                     Object config) throws Exception {
        return replace((String) null, pluginId, replacement, config);
    }

    @Override
    public synchronized DynamicPluginStatus replace(String requestId, String pluginId,
                                                     CodePilotPlugin replacement,
                                                     Object config) throws Exception {
        return replaceManaged(DynamicPluginManagementRequest.trustedHost(requestId, pluginId),
                requestId, pluginId, replacement, config);
    }

    @Override
    public synchronized DynamicPluginStatus replace(DynamicPluginManagementRequest request,
                                                     String pluginId,
                                                     CodePilotPlugin replacement,
                                                     Object config) throws Exception {
        Objects.requireNonNull(request, "management request");
        return replaceManaged(request, request.requestId(), pluginId, replacement, config);
    }

    private DynamicPluginStatus replaceManaged(DynamicPluginManagementRequest managementRequest,
                                               String requestId, String pluginId,
                                               CodePilotPlugin replacement,
                                               Object config) throws Exception {
        ensureOpen();
        ensureDynamicOperationsEnabled();
        Objects.requireNonNull(replacement, "replacement");
        PluginDescriptor replacementDescriptor = Objects.requireNonNull(
                replacement.descriptor(), "replacement descriptor");
        if (!pluginId.equals(replacementDescriptor.id())) {
            throw new IllegalArgumentException("replacement id must equal '" + pluginId + "'");
        }
        CapabilityManifest replacementManifest = Objects.requireNonNull(
                replacement.capabilities(config), "replacement capability manifest");
        validateDefinition(pluginId, replacementDescriptor, replacementManifest, config);
        return executeAuthorizedManagement(managementRequest,
                DynamicPluginManagementOperation.REPLACE, "replace", pluginId,
                () -> replaceNow(requestId, pluginId, replacement, replacementDescriptor,
                        replacementManifest, config),
                () -> status(requireEntry(pluginId)));
    }

    private DynamicPluginStatus replaceNow(String requestId, String pluginId,
                                            CodePilotPlugin replacement,
                                            PluginDescriptor replacementDescriptor,
                                            CapabilityManifest replacementManifest,
                                            Object config) throws Exception {
        DynamicPluginStatus cached = cached(requestId, "replace:" + pluginId);
        if (cached != null) return cached;
        Entry original = requireEntry(pluginId);
        if (original.external) throw new PluginLoadException(
                "static plugin cannot be replaced by dynamic manager: " + pluginId);
        rejectCleanupFailed(original, "replace");
        cancelAutomaticRetry(original);
        List<Entry> dependents = activeDependentsOf(original);
        rejectStaticDependents(original, dependents, "replace");
        DescendantImpact descendantImpact = descendantImpact(original);
        if (!descendantImpact.staticConsumers().isEmpty()) {
            throw new PluginLoadException("cannot replace dynamic plugin '" + pluginId
                    + "'; static descendant consumers hold its capabilities: "
                    + descendantImpact.staticConsumers());
        }
        boolean wasActive = original.state == DynamicPluginState.ACTIVE;
        original.trigger = DynamicPluginTrigger.REPLACE;
        if (wasActive) {
            for (Entry dependent : reverseActivation(dependents)) {
                dependent.trigger = DynamicPluginTrigger.REPLACE;
                deactivate(dependent, "provider-replaced");
            }
            original.trigger = DynamicPluginTrigger.REPLACE;
            deactivate(original, "replaced");
        }
        entries.remove(pluginId);
        Entry candidate = new Entry(replacement, replacementDescriptor, replacementManifest, config,
                DynamicPluginSource.HOST_INSTANCE);
        candidate.trigger = DynamicPluginTrigger.REPLACE;
        entries.put(pluginId, candidate);
        setState(candidate, DynamicPluginState.DISCOVERED, "replacement");
        try {
            reconcile();
            if (wasActive && candidate.state != DynamicPluginState.ACTIVE) {
                throw new PluginLoadException("replacement plugin did not become active: " + pluginId);
            }
            DynamicPluginStatus result = status(candidate);
            remember(requestId, "replace:" + pluginId, result);
            return result;
        } catch (Exception failure) {
            if (failure instanceof ReconciliationLimitException) throw failure;
            cleanupAfterFailedReplacement(candidate, failure);
            if (candidate.cleanupFailed) {
                throw new PluginLoadException("replacement cleanup failed for dynamic plugin '"
                        + pluginId + "'; explicit force isolation is required", failure);
            }
            entries.remove(pluginId, candidate);
            original.trigger = DynamicPluginTrigger.REPLACE;
            setState(original, DynamicPluginState.DISCOVERED,
                    "restoring-after-replacement-failure");
            entries.put(pluginId, original);
            try {
                reconcile();
                if (wasActive && original.state != DynamicPluginState.ACTIVE) {
                    throw new PluginLoadException("original plugin did not return to active state: "
                            + pluginId);
                }
            } catch (Exception restoreFailure) {
                failure.addSuppressed(restoreFailure);
                original.trigger = DynamicPluginTrigger.REPLACE;
                original.failureType = restoreFailure.getClass().getSimpleName();
                setState(original, DynamicPluginState.FAILED,
                        "replacement-restore-failed");
            }
            throw new PluginLoadException("failed to replace dynamic plugin '" + pluginId + "'", failure);
        }
    }

    public synchronized Map<String, DynamicPluginStatus> statuses() {
        LinkedHashMap<String, DynamicPluginStatus> result = new LinkedHashMap<>();
        CapabilityRegistry registry = capabilities();
        entries.forEach((id, entry) -> result.put(id, status(entry, registry)));
        return Map.copyOf(result);
    }

    public synchronized List<String> activePluginIds() {
        return entries.values().stream().filter(entry -> entry.state == DynamicPluginState.ACTIVE)
                .map(entry -> entry.descriptor.id()).toList();
    }

    /** Returns interface names only; service instances and configuration remain private. */
    public synchronized Map<String, PluginActivationAudit> activationAudits() {
        LinkedHashMap<String, PluginActivationAudit> result = new LinkedHashMap<>();
        entries.forEach((id, entry) -> {
            Set<String> queries = entry.context == null
                    ? entry.resolvedServices : entry.context.resolvedServiceQueries();
            result.put(id, new PluginActivationAudit(id, entry.activationGeneration,
                    entry.registeredCapabilities, queries));
        });
        return Map.copyOf(result);
    }

    public synchronized long reconciliationVersion() {
        return reconciliationVersion;
    }

    public synchronized int requestHistorySize() {
        return requests.size();
    }

    @Override
    public synchronized DynamicRuntimeSnapshot snapshot() {
        return new DynamicRuntimeSnapshot(reconciliationVersion, capabilitySnapshotVersion,
                stable && !reconciling && pendingManagementOperations.isEmpty(),
                statuses(), activePluginIds());
    }

    /** Returns an immutable directory snapshot without transferring service ownership. */
    public synchronized CapabilityRegistry capabilities() {
        CapabilityRegistry cached = cachedCapabilities;
        if (cached != null && cached.snapshotVersion() == capabilitySnapshotVersion) {
            return cached;
        }
        cached = capabilitiesExcluding(null);
        cachedCapabilities = cached;
        return cached;
    }

    private CapabilityRegistry capabilitiesExcluding(Entry excluded) {
        return capabilitiesWithInherited(inheritedCapabilities, excluded);
    }

    private CapabilityRegistry capabilitiesWithInherited(CapabilityRegistry inherited,
                                                           Entry excluded) {
        LinkedHashMap<CapabilityKey, List<CapabilityProvider>> providers = new LinkedHashMap<>();
        inherited.providers().forEach((key, values) ->
                providers.put(key, new ArrayList<>(values)));
        for (Entry entry : entries.values()) {
            if (entry == excluded) continue;
            if (entry.state != DynamicPluginState.ACTIVE) continue;
            ServiceScope providerScope = resolveScope(entry.descriptor);
            for (CapabilityOffer offer : entry.manifest.offers()) {
                if (offer.key().contract() == LegacyPluginPresence.class) continue;
                providers.computeIfAbsent(offer.key(), ignored -> new ArrayList<>())
                        .add(new CapabilityProvider(entry.descriptor.id(), entry.descriptor.version(),
                                offer, entry.activationGeneration, providerScope));
            }
        }
        providers.values().forEach(value -> value.sort(Comparator
                .comparing((CapabilityProvider item) -> item.offer().version(),
                        (left, right) -> CapabilityVersion.compare(right, left))
                .thenComparing(CapabilityProvider::pluginId)));
        return new CapabilityRegistry(capabilitySnapshotVersion, providers);
    }

    private CapabilityRegistry capabilitiesIncluding(Entry candidate, long generation) {
        CapabilityRegistry current = capabilities();
        LinkedHashMap<CapabilityKey, List<CapabilityProvider>> providers = new LinkedHashMap<>();
        current.providers().forEach((key, values) ->
                providers.put(key, new ArrayList<>(values)));
        ServiceScope providerScope = resolveScope(candidate.descriptor);
        for (CapabilityOffer offer : candidate.manifest.offers()) {
            if (offer.key().contract() == LegacyPluginPresence.class) continue;
            providers.computeIfAbsent(offer.key(), ignored -> new ArrayList<>())
                    .add(new CapabilityProvider(candidate.descriptor.id(),
                            candidate.descriptor.version(), offer, generation, providerScope));
        }
        return new CapabilityRegistry(capabilitySnapshotVersion + 1, providers);
    }

    @Override
    public synchronized DynamicRuntimeMetrics metrics() {
        long activeLeases = entries.values().stream().mapToLong(entry -> entry.inFlight).sum();
        return new DynamicRuntimeMetrics(reconciliationCount, reconciliationActions,
                lastReconciliationNanos, maxReconciliationNanos, activeLeases,
                quiesceCount, totalQuiesceNanos, quiesceTimeouts,
                automaticRetryAttempts, automaticRetrySuccesses, automaticRetryExhausted,
                queuedManagementOperations, queuedManagementFailures);
    }

    @Override
    public synchronized List<DynamicPluginManagementAudit> managementAudit() {
        return List.copyOf(managementAudit);
    }

    @Override
    public synchronized void close() throws Exception {
        if (deliveringRuntimeEvent && !closed) {
            enqueueManagement("close", "", null, null, () -> {
                closeNow();
                return null;
            });
            return;
        }
        managementDepth++;
        try {
            closeNow();
        } finally {
            if (managementDepth == 1 && !closed) drainManagementQueue();
            managementDepth--;
        }
    }

    private void closeNow() throws Exception {
        if (closed) return;
        closed = true;
        queuedManagementFailures += pendingManagementOperations.size();
        pendingManagementOperations.clear();
        entries.values().forEach(this::cancelAutomaticRetry);
        retryExecutor.shutdownNow();
        Exception failure = null;
        for (DynamicPluginManager child : List.copyOf(children)) {
            try { child.close(); }
            catch (Exception closeFailure) {
                if (failure == null) failure = closeFailure;
                else failure.addSuppressed(closeFailure);
            }
        }
        children.clear();
        for (Entry entry : reverseActivation(new ArrayList<>(entries.values()))) {
            if (entry.registration == null) continue;
            if (entry.external) continue;
            try {
                entry.trigger = DynamicPluginTrigger.CLOSE;
                deactivate(entry, "runtime-closed");
            } catch (Exception closeFailure) {
                if (failure == null) failure = closeFailure;
                else failure.addSuppressed(closeFailure);
            }
        }
        entries.clear();
        if (parent != null) parent.unregisterChild(this);
        if (failure != null) throw failure;
    }

    private void reconcile() throws Exception {
        if (reconciling) return;
        reconciling = true;
        long started = System.nanoTime();
        int actions = 0;
        boolean completed = false;
        try {
            boolean changed;
                do {
                    changed = false;
                    reconciliationVersion++;
                    for (Entry entry : new ArrayList<>(entries.values())) {
                    if (entry.state == DynamicPluginState.ACTIVE) {
                        String requiredReason = missingReason(entry);
                        if (!requiredReason.isBlank()) {
                            if (entry.external) {
                                throw new PluginLoadException("static plugin '"
                                        + entry.descriptor.id()
                                        + "' cannot be stopped after a required capability change");
                            }
                            requireActionBudget(actions);
                            entry.trigger = DynamicPluginTrigger.DEPENDENCY_CHANGE;
                            deactivate(entry, "required-capability-changed");
                            changed = true;
                            actions++;
                            continue;
                        }
                        if (!entry.requiredBindings.equals(requiredBindings(entry))) {
                            if (entry.external) {
                                throw new PluginLoadException("static plugin '"
                                        + entry.descriptor.id()
                                        + "' cannot be restarted after a required capability rebind");
                            }
                            requireActionBudget(actions);
                            entry.trigger = DynamicPluginTrigger.DEPENDENCY_CHANGE;
                            deactivate(entry, "required-capability-changed");
                            changed = true;
                            actions++;
                            continue;
                        }
                        if (optionalCapabilityChanged(entry)) {
                            if (entry.external) {
                                throw new PluginLoadException("static plugin '"
                                        + entry.descriptor.id()
                                        + "' cannot be restarted after an optional capability change");
                            }
                            requireActionBudget(actions);
                            entry.trigger = DynamicPluginTrigger.DEPENDENCY_CHANGE;
                            deactivate(entry, "optional-capability-changed");
                            changed = true;
                            actions++;
                        }
                        continue;
                    }
                    if (entry.state == DynamicPluginState.FAILED) continue;
                    String reason = missingReason(entry);
                    if (!reason.isBlank()) {
                        setState(entry, DynamicPluginState.WAITING, reason);
                        continue;
                    }
                    if (entry.state == DynamicPluginState.WAITING
                            || entry.state == DynamicPluginState.INACTIVE) {
                        entry.trigger = DynamicPluginTrigger.DEPENDENCY_CHANGE;
                    }
                    requireActionBudget(actions);
                    activate(entry);
                    changed = true;
                    actions++;
                }
            } while (changed);
            completed = true;
        } finally {
            long elapsed = Math.max(0, System.nanoTime() - started);
            reconciliationCount++;
            reconciliationActions += actions;
            lastReconciliationNanos = elapsed;
            maxReconciliationNanos = Math.max(maxReconciliationNanos, elapsed);
            reconciling = false;
            stable = completed;
        }
    }

    private void requireActionBudget(int completedActions) throws ReconciliationLimitException {
        if (completedActions >= runtimeConfig.maxReconciliationActions()) {
            throw new ReconciliationLimitException(
                    "dynamic plugin reconciliation action limit reached: "
                            + runtimeConfig.maxReconciliationActions());
        }
    }

    private void cleanupAfterFailedReplacement(Entry candidate, Exception failure) {
        if (candidate.state != DynamicPluginState.ACTIVE) return;
        try {
            deactivate(candidate, "replacement-failed");
        } catch (Exception cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private void activate(Entry entry) throws Exception {
        setState(entry, DynamicPluginState.ACTIVATING, "");
        PluginContext context = null;
        Registration pluginRegistration = null;
        try {
            validateExclusiveOffers(entry);
            if (hasStaticConsumerTree()) {
                verifyStaticConsumersAccept(capabilitiesIncluding(entry, activationSequence + 1));
            }
            context = new PluginContext(entry.descriptor, services, events,
                    resolveScope(entry.descriptor), entry.config, true);
            pluginRegistration = entry.plugin.mount(context);
            if (pluginRegistration == null) throw new IllegalStateException("plugin returned null registration");
            Set<CapabilityKey> registeredCapabilities = context.stagedCapabilityKeys();
            entry.registeredCapabilities = registeredCapabilities;
            entry.resolvedServices = context.resolvedServiceQueries();
            for (CapabilityKey registered : registeredCapabilities) {
                if (!securityPolicy.permitsContract(registered)) {
                    throw new SecurityException("dynamic plugin '" + entry.descriptor.id()
                            + " registered a service outside the host contract boundary: "
                            + registered.contract().getName());
                }
                if (entry.source != DynamicPluginSource.STATIC_RUNTIME
                        && !securityPolicy.permits(entry.descriptor.id(), registered)) {
                    throw new SecurityException("dynamic plugin '" + entry.descriptor.id()
                            + " is not authorized to register protected capability "
                            + registered.contract().getName());
                }
            }
            for (CapabilityOffer offer : entry.manifest.offers()) {
                if (offer.key().contract() != LegacyPluginPresence.class
                        && !registeredCapabilities.contains(offer.key())) {
                    throw new IllegalStateException("declared capability was not registered: " + offer.key());
                }
            }
            context.commit();
            CompositeRegistration registration = new CompositeRegistration();
            registration.add(context.ownedRegistrations());
            registration.add(pluginRegistration);
            pluginRegistration = null;
            entry.context = context;
            entry.registration = registration;
            entry.cleanupFailed = false;
            entry.nextRetryAtMillis = 0;
            entry.activationGeneration = ++activationSequence;
            entry.requiredBindings = requiredBindings(entry);
            entry.optionalBindings = optionalBindings(entry);
            activationOrder.remove(entry.descriptor.id());
            activationOrder.add(entry.descriptor.id());
            setState(entry, DynamicPluginState.ACTIVE, "");
            publishCapabilities(entry, true);
        } catch (Exception failure) {
            if (pluginRegistration != null) {
                try { pluginRegistration.close(); }
                catch (Exception closeFailure) {
                    entry.cleanupFailed = true;
                    failure.addSuppressed(closeFailure);
                }
            }
            if (context != null) {
                try { context.close(); }
                catch (Exception closeFailure) {
                    entry.cleanupFailed = true;
                    failure.addSuppressed(closeFailure);
                }
            }
            entry.context = null;
            entry.registration = null;
            entry.failureType = failure.getClass().getSimpleName();
            setState(entry, DynamicPluginState.FAILED, safeMessage(failure));
            if (entry.cleanupFailed) entry.reasonCode = DynamicPluginReasonCode.CLEANUP_FAILED;
            throw new PluginLoadException("failed to activate dynamic plugin '"
                    + entry.descriptor.id() + "'", failure);
        }
    }

    private void deactivate(Entry entry, String reason) throws Exception {
        if (entry.registration == null || entry.external) return;
        prepareChildrenForRemoval(entry);
        long started = System.nanoTime();
        setState(entry, DynamicPluginState.QUIESCING, reason);
        try {
            long deadline = System.nanoTime() + quiesceTimeoutNanos;
            if (entry.leaseOwners.containsKey(Thread.currentThread())) {
                throw new IllegalStateException("cannot quiesce capability while caller holds a lease: "
                        + entry.descriptor.id());
            }
            while (entry.inFlight > 0 && System.nanoTime() < deadline) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            }
            if (entry.inFlight > 0) {
                quiesceTimeouts++;
                invokeCancellationStrategies(entry, reason);
                String cancellation = entry.cancellationFailureType.isBlank()
                        ? "" : ", cancellation=" + entry.cancellationFailureType;
                throw new IllegalStateException("capability provider did not quiesce: "
                        + entry.descriptor.id() + ", inFlight=" + entry.inFlight + cancellation);
            }
            setState(entry, DynamicPluginState.DEACTIVATING, reason);
            try {
                entry.registration.close();
            } catch (Exception cleanupFailure) {
                entry.cleanupFailed = true;
                throw cleanupFailure;
            }
            entry.registration = null;
            entry.context = null;
            activationOrder.remove(entry.descriptor.id());
            setState(entry, DynamicPluginState.INACTIVE, reason);
            publishCapabilities(entry, false);
        } catch (Exception failure) {
            CompositeRegistration failedRegistration = entry.registration;
            entry.registration = null;
            entry.context = null;
            if (failedRegistration != null) {
                try { failedRegistration.close(); }
                catch (Exception cleanupFailure) {
                    entry.cleanupFailed = true;
                    if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
                }
                publishCapabilities(entry, false);
            }
            entry.failureType = failure.getClass().getSimpleName();
            setState(entry, DynamicPluginState.FAILED, safeMessage(failure));
            if (entry.cleanupFailed) entry.reasonCode = DynamicPluginReasonCode.CLEANUP_FAILED;
            throw failure;
        } finally {
            quiesceCount++;
            totalQuiesceNanos += Math.max(0, System.nanoTime() - started);
        }
    }

    private void invokeCancellationStrategies(Entry entry, String reason) {
        for (CapabilityOffer offer : entry.manifest.offers()) {
            try {
                CapabilityCancellationStrategy strategy = entry.plugin
                        .cancellationStrategy(offer.key());
                if (strategy != null) {
                    strategy.cancel(new CapabilityCancellationStrategy.CancellationRequest(
                            entry.descriptor.id(), offer.key(), reason, entry.inFlight));
                }
            } catch (Exception cancellationFailure) {
                entry.cancellationFailureType = cancellationFailure.getClass().getSimpleName();
                entry.cancellationFailureReason = safeMessage(cancellationFailure);
            }
        }
    }

    @SuppressWarnings("unchecked")
    <T> CapabilityLease<T> acquire(CapabilityKey key) throws Exception {
        DynamicPluginManager inheritedOwner;
        synchronized (this) {
            ensureOpen();
            CapabilityProvider selected = selectLeaseProvider(key);
            Entry local = entries.get(selected.pluginId());
            if (local != null && resolveScope(local.descriptor).equals(selected.scope())
                    && (local.state != DynamicPluginState.ACTIVE
                    || local.activationGeneration != selected.activationGeneration())) {
                throw new IllegalStateException("capability unavailable: "
                        + key.contract().getName() + "/" + key.qualifier());
            }
            if (local != null && !resolveScope(local.descriptor).equals(selected.scope())) {
                local = null;
            }
            if (local != null) {
                T service = (T) (key.qualifier().isBlank()
                        ? services.findSingleton(resolveScope(local.descriptor),
                                key.contract()).orElse(null)
                        : services.findProvider(resolveScope(local.descriptor), key.contract(),
                                key.qualifier()).orElse(null));
                if (service == null) {
                    throw new IllegalStateException("capability registration missing: " + key);
                }
                local.inFlight++;
                local.leaseOwners.merge(Thread.currentThread(), 1, Integer::sum);
                return new Lease<>(service, local, local.activationGeneration, this);
            }
            inheritedOwner = parent;
        }
        if (inheritedOwner == null) {
            throw new IllegalStateException("capability owner missing: " + key);
        }
        return inheritedOwner.acquire(key);
    }

    private CapabilityProvider selectLeaseProvider(CapabilityKey key) {
        CapabilityProvider selected = null;
        int selectedDistance = Integer.MAX_VALUE;
        for (CapabilityProvider candidate : capabilities().candidates(key)) {
            int distance = scopeDistance(candidate.scope());
            if (distance < 0) continue;
            if (selected == null || distance < selectedDistance
                    || (distance == selectedDistance && compareLeaseProviders(candidate, selected) < 0)) {
                selected = candidate;
                selectedDistance = distance;
            }
        }
        if (selected == null) {
            throw new IllegalStateException("capability unavailable: "
                    + key.contract().getName() + "/" + key.qualifier());
        }
        return selected;
    }

    private static int compareLeaseProviders(CapabilityProvider left,
                                             CapabilityProvider right) {
        int version = CapabilityVersion.compare(right.offer().version(), left.offer().version());
        return version != 0 ? version : left.pluginId().compareTo(right.pluginId());
    }

    private void validateExclusiveOffers(Entry candidate) {
        for (CapabilityOffer offer : candidate.manifest.offers()) {
            if (!offer.exclusive()) continue;
            boolean conflict = entries.values().stream()
                    .filter(entry -> entry != candidate && entry.state == DynamicPluginState.ACTIVE)
                    .filter(entry -> resolveScope(entry.descriptor)
                            .equals(resolveScope(candidate.descriptor)))
                    .flatMap(entry -> entry.manifest.offers().stream())
                    .anyMatch(existing -> existing.key().equals(offer.key())
                            && (existing.exclusive() || offer.exclusive()));
            if (conflict) throw new IllegalStateException("exclusive capability already provided: " + offer.key());
        }
    }

    private void validateSecurity(String pluginId, CapabilityManifest manifest,
                                  boolean trustedStartup) {
        for (CapabilityOffer offer : manifest.offers()) {
            if (!securityPolicy.permitsContract(offer.key())) {
                throw new SecurityException("dynamic plugin '" + pluginId
                        + "' uses capability contract outside the host boundary: "
                        + offer.key().contract().getName());
            }
            if (parent != null && securityPolicy.protectedContracts()
                    .contains(offer.key().contract().getName())) {
                throw new SecurityException("child scope plugin '" + pluginId
                        + "' cannot override protected parent capability "
                        + offer.key().contract().getName());
            }
            if (!trustedStartup && !securityPolicy.permits(pluginId, offer.key())) {
                throw new SecurityException("dynamic plugin '" + pluginId
                        + "' is not authorized to provide protected capability "
                        + offer.key().contract().getName());
            }
        }
        for (CapabilityRequirement requirement : manifest.requirements()) {
            if (!securityPolicy.permitsContract(requirement.key())) {
                throw new SecurityException("dynamic plugin '" + pluginId
                        + "' requires capability contract outside the host boundary: "
                        + requirement.key().contract().getName());
            }
        }
    }

    private void validateDefinition(String pluginId, PluginDescriptor descriptor,
                                    CapabilityManifest manifest, Object config) {
        validateDefinition(pluginId, descriptor, manifest, config, false);
    }

    private void validateDefinition(String pluginId, PluginDescriptor descriptor,
                                    CapabilityManifest manifest, Object config,
                                    boolean trustedStartup) {
        resolveScope(descriptor);
        if (config != null && !descriptor.configType().isInstance(config)) {
            throw new IllegalArgumentException("plugin '" + pluginId + "' config is not a "
                    + descriptor.configType().getName());
        }
        validateSecurity(pluginId, manifest, trustedStartup);
    }

    private synchronized void release(Entry provider) {
        if (provider.inFlight > 0) provider.inFlight--;
        Thread owner = Thread.currentThread();
        Integer count = provider.leaseOwners.get(owner);
        if (count != null) {
            if (count <= 1) provider.leaseOwners.remove(owner);
            else provider.leaseOwners.put(owner, count - 1);
        }
        notifyAll();
    }

    private String missingReason(Entry entry) {
        if (entry.manifest.requirements().stream()
                .noneMatch(requirement -> requirement.kind() == RequirementKind.REQUIRED)) {
            return "";
        }
        List<String> missing = new ArrayList<>();
        List<String> ambiguous = new ArrayList<>();
        CapabilityRegistry registry = capabilities();
        Map<CapabilityRequirement, CapabilityBinding> resolved = bindings(entry, registry).stream()
                .collect(java.util.stream.Collectors.toMap(
                        CapabilityBinding::requirement, binding -> binding));
        for (CapabilityRequirement requirement : entry.manifest.requirements()) {
            if (requirement.kind() != RequirementKind.REQUIRED) continue;
            CapabilityBinding binding = resolved.get(requirement);
            if (binding.state() == CapabilityBindingState.BOUND) continue;
            String candidates = binding.providers().stream()
                    .map(provider -> provider.pluginId() + "@" + provider.offer().version())
                    .sorted().collect(java.util.stream.Collectors.joining(","));
            if (binding.state() == CapabilityBindingState.AMBIGUOUS) {
                ambiguous.add(requirement.key().displayName() + " candidates=[" + candidates + "]");
            } else {
                String constraint = requirement.versionConstraint().isBlank()
                        ? "any" : requirement.versionConstraint();
                missing.add(requirement.key().displayName() + " requires=" + constraint
                        + " candidates=[" + candidates + "]");
            }
        }
        if (!ambiguous.isEmpty()) return "ambiguous-capability:" + String.join(",", ambiguous);
        if (missing.isEmpty()) return "";
        return inDependencyCycle(entry, new LinkedHashSet<>())
                ? "dependency-cycle:" + String.join(",", missing)
                : "missing-capability:" + String.join(",", missing);
    }

    private boolean optionalCapabilityChanged(Entry entry) {
        boolean tracksOptional = entry.manifest.requirements().stream()
                .anyMatch(requirement -> requirement.kind() == RequirementKind.OPTIONAL
                        && requirement.changePolicy() == CapabilityChangePolicy.RESTART_ON_CHANGE);
        return tracksOptional && !entry.optionalBindings.equals(optionalBindings(entry));
    }

    private Map<CapabilityKey, String> requiredBindings(Entry entry) {
        if (entry.manifest.requirements().stream()
                .noneMatch(requirement -> requirement.kind() == RequirementKind.REQUIRED)) {
            return Map.of();
        }
        return requiredBindings(entry, capabilities());
    }

    private Map<CapabilityKey, String> requiredBindings(Entry entry,
                                                        CapabilityRegistry registry) {
        LinkedHashMap<CapabilityKey, String> result = new LinkedHashMap<>();
        bindings(entry, registry).stream()
                .filter(binding -> binding.requirement().kind() == RequirementKind.REQUIRED)
                .forEach(binding -> result.put(binding.requirement().key(), binding.providers().stream()
                        .map(provider -> provider.pluginId() + "#"
                                + provider.activationGeneration() + ":"
                                + provider.scope().id() + "@"
                                + provider.offer().version())
                        .sorted().collect(java.util.stream.Collectors.joining(","))));
        return Map.copyOf(result);
    }

    private Map<CapabilityKey, String> optionalBindings(Entry entry) {
        if (entry.manifest.requirements().stream().noneMatch(requirement ->
                requirement.kind() == RequirementKind.OPTIONAL
                        && requirement.changePolicy() == CapabilityChangePolicy.RESTART_ON_CHANGE)) {
            return Map.of();
        }
        return optionalBindings(entry, capabilities());
    }

    private Map<CapabilityKey, String> optionalBindings(Entry entry,
                                                        CapabilityRegistry registry) {
        LinkedHashMap<CapabilityKey, String> result = new LinkedHashMap<>();
        ServiceScope consumerScope = resolveScope(entry.descriptor);
        entry.manifest.requirements().stream()
                .filter(requirement -> requirement.kind() == RequirementKind.OPTIONAL
                        && requirement.changePolicy() == CapabilityChangePolicy.RESTART_ON_CHANGE)
                .forEach(requirement -> result.put(requirement.key(), registry
                        .candidates(requirement, consumerScope).stream()
                        .map(provider -> provider.pluginId() + "#"
                                + provider.activationGeneration() + ":"
                                + provider.offer().key().qualifier() + "@"
                                + provider.offer().version())
                        .sorted().collect(java.util.stream.Collectors.joining(","))));
        return Map.copyOf(result);
    }

    private synchronized void verifyStaticConsumersAccept(CapabilityRegistry prospective)
            throws PluginLoadException {
        for (Entry entry : entries.values()) {
            if (!entry.external || entry.state != DynamicPluginState.ACTIVE) continue;
            if (!entry.requiredBindings.equals(requiredBindings(entry, prospective))) {
                throw new PluginLoadException("new capability would rebind static plugin '"
                        + scope.id() + ":" + entry.descriptor.id() + "'");
            }
            boolean tracksOptional = entry.manifest.requirements().stream()
                    .anyMatch(requirement -> requirement.kind() == RequirementKind.OPTIONAL
                            && requirement.changePolicy()
                            == CapabilityChangePolicy.RESTART_ON_CHANGE);
            if (tracksOptional
                    && !entry.optionalBindings.equals(optionalBindings(entry, prospective))) {
                throw new PluginLoadException("new capability would restart static plugin '"
                        + scope.id() + ":" + entry.descriptor.id() + "'");
            }
        }
        for (DynamicPluginManager child : List.copyOf(children)) {
            child.verifyStaticConsumersAccept(
                    child.capabilitiesWithInherited(prospective, null));
        }
    }

    private synchronized boolean hasStaticConsumerTree() {
        if (entries.values().stream().anyMatch(entry ->
                entry.external && entry.state == DynamicPluginState.ACTIVE)) {
            return true;
        }
        for (DynamicPluginManager child : List.copyOf(children)) {
            if (child.hasStaticConsumerTree()) return true;
        }
        return false;
    }

    private List<CapabilityOffer> matchingOffers(CapabilityRequirement requirement) {
        if (requirement.key().contract() != LegacyPluginPresence.class) {
            return capabilities().candidates(requirement, scope).stream()
                    .map(CapabilityProvider::offer).toList();
        }
        return entries.values().stream()
                .filter(entry -> entry.state == DynamicPluginState.ACTIVE)
                .flatMap(entry -> entry.manifest.offers().stream())
                .filter(offer -> matchesKey(requirement, offer))
                .filter(offer -> CapabilityVersion.matches(offer.version(), requirement.versionConstraint()))
                .sorted((left, right) -> {
                    int version = CapabilityVersion.compare(right.version(), left.version());
                    return version != 0 ? version : left.key().qualifier().compareTo(right.key().qualifier());
                })
                .toList();
    }

    private boolean matchesKey(CapabilityRequirement requirement, CapabilityOffer offer) {
        if (offer.key().contract() != requirement.key().contract()) return false;
        return requirement.selection() == SelectionPolicy.EXACT_QUALIFIER
                ? offer.key().qualifier().equals(requirement.key().qualifier())
                : requirement.key().qualifier().isBlank()
                || offer.key().qualifier().equals(requirement.key().qualifier());
    }

    private boolean inDependencyCycle(Entry current, Set<Entry> path) {
        if (!path.add(current)) return true;
        ServiceScope consumerScope = resolveScope(current.descriptor);
        for (CapabilityRequirement requirement : current.manifest.requirements()) {
            if (requirement.kind() != RequirementKind.REQUIRED) continue;
            for (Entry candidate : entries.values()) {
                if (candidate == current || candidate.state == DynamicPluginState.REMOVED) continue;
                if (!isVisible(resolveScope(candidate.descriptor), consumerScope)) continue;
                boolean provides = candidate.manifest.offers().stream()
                        .anyMatch(offer -> matchesKey(requirement, offer)
                                && CapabilityVersion.matches(offer.version(), requirement.versionConstraint()));
                if (provides && inDependencyCycle(candidate, new LinkedHashSet<>(path))) return true;
            }
        }
        return false;
    }

    private List<Entry> activeDependentsOf(Entry provider) {
        LinkedHashSet<Entry> result = new LinkedHashSet<>();
        LinkedHashSet<Entry> frontier = new LinkedHashSet<>();
        frontier.add(provider);
        while (!frontier.isEmpty()) {
            Entry current = frontier.removeFirst();
            CapabilityRegistry registry = capabilities();
            entries.values().stream()
                    .filter(entry -> entry != current && entry.state == DynamicPluginState.ACTIVE)
                    .filter(entry -> bindings(entry, registry).stream()
                            .filter(binding -> binding.requirement().kind() == RequirementKind.REQUIRED)
                            .flatMap(binding -> binding.providers().stream())
                            .anyMatch(bound -> bound.pluginId().equals(current.descriptor.id())
                                    && bound.activationGeneration() == current.activationGeneration))
                    .filter(result::add)
                    .forEach(frontier::add);
        }
        return List.copyOf(result);
    }

    private DescendantImpact descendantImpact(Entry provider) {
        DescendantImpact result = DescendantImpact.empty();
        CapabilityRegistry withoutProvider = capabilitiesExcluding(provider);
        ServiceScope providerScope = resolveScope(provider.descriptor);
        for (DynamicPluginManager child : List.copyOf(children)) {
            result = result.merge(child.descendantImpact(
                    provider.descriptor.id(), provider.activationGeneration,
                    providerScope, withoutProvider));
        }
        return result;
    }

    private synchronized DescendantImpact descendantImpact(String providerId,
                                                            long providerGeneration,
                                                            ServiceScope providerScope,
                                                            CapabilityRegistry inheritedWithout) {
        CapabilityRegistry current = capabilities();
        CapabilityRegistry alternatives = capabilitiesWithInherited(inheritedWithout, null);
        List<String> staticConsumers = new ArrayList<>();
        List<String> blockingConsumers = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.state != DynamicPluginState.ACTIVE) continue;
            List<CapabilityBinding> affected = bindings(entry, current).stream()
                    .filter(binding -> binding.requirement().kind() == RequirementKind.REQUIRED)
                    .filter(binding -> binding.providers().stream().anyMatch(provider ->
                            provider.pluginId().equals(providerId)
                                    && provider.activationGeneration() == providerGeneration
                                    && provider.scope().equals(providerScope)))
                    .toList();
            if (affected.isEmpty()) continue;
            String consumerId = scope.id() + ":" + entry.descriptor.id();
            if (entry.external) staticConsumers.add(consumerId);
            boolean canRebind = affected.stream().allMatch(binding -> {
                try {
                    return !alternatives.select(binding.requirement(),
                            runtimeConfig.preferencesFor(binding.requirement().key()),
                            resolveScope(entry.descriptor)).isEmpty();
                } catch (IllegalStateException ambiguity) {
                    return false;
                }
            });
            if (!canRebind) blockingConsumers.add(consumerId);
        }
        DescendantImpact result = new DescendantImpact(staticConsumers, blockingConsumers);
        for (DynamicPluginManager child : List.copyOf(children)) {
            result = result.merge(child.descendantImpact(providerId, providerGeneration,
                    providerScope, alternatives));
        }
        return result;
    }

    private boolean canRebindWithout(Entry consumer, Entry provider) {
        CapabilityRegistry current = capabilities();
        CapabilityRegistry alternatives = capabilitiesExcluding(provider);
        ServiceScope consumerScope = resolveScope(consumer.descriptor);
        for (CapabilityBinding binding : bindings(consumer, current)) {
            if (binding.requirement().kind() != RequirementKind.REQUIRED) continue;
            boolean usesProvider = binding.providers().stream().anyMatch(bound ->
                    bound.pluginId().equals(provider.descriptor.id())
                            && bound.activationGeneration() == provider.activationGeneration);
            if (!usesProvider) continue;
            try {
                if (alternatives.select(binding.requirement(), List.of(), consumerScope).isEmpty()) return false;
            } catch (IllegalStateException ambiguity) {
                return false;
            }
        }
        return true;
    }

    private static void rejectStaticDependents(Entry provider, List<Entry> dependents,
                                               String operation) throws PluginLoadException {
        List<String> staticConsumers = dependents.stream()
                .filter(entry -> entry.external)
                .map(entry -> entry.descriptor.id())
                .sorted()
                .toList();
        if (!staticConsumers.isEmpty()) {
            throw new PluginLoadException("cannot " + operation + " dynamic plugin '"
                    + provider.descriptor.id() + "'; static consumers hold its capabilities: "
                    + staticConsumers);
        }
    }

    private List<Entry> reverseActivation(List<Entry> candidates) {
        Map<String, Entry> byId = new LinkedHashMap<>();
        candidates.forEach(entry -> byId.put(entry.descriptor.id(), entry));
        List<Entry> result = new ArrayList<>();
        for (int index = activationOrder.size() - 1; index >= 0; index--) {
            Entry entry = byId.get(activationOrder.get(index));
            if (entry != null) result.add(entry);
        }
        candidates.stream().filter(entry -> !result.contains(entry))
                .sorted(Comparator.comparing(item -> item.descriptor.id()))
                .forEach(result::add);
        return result;
    }

    private ServiceScope resolveScope(PluginDescriptor descriptor) {
        ServiceScope current = scope;
        while (current != null && !descriptor.scopeSupport().contains(current.type())) {
            current = current.parent();
        }
        if (current == null) throw new IllegalArgumentException("plugin '" + descriptor.id()
                + "' does not support scope " + scope.type());
        return current;
    }

    private int scopeDistance(ServiceScope providerScope) {
        int distance = 0;
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            if (current.equals(providerScope)) return distance;
            distance++;
        }
        return Integer.MAX_VALUE;
    }

    private static boolean isVisible(ServiceScope providerScope, ServiceScope consumerScope) {
        for (ServiceScope current = consumerScope; current != null; current = current.parent()) {
            if (current.equals(providerScope)) return true;
        }
        return false;
    }

    private Entry requireEntry(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) throw new IllegalArgumentException("plugin id is required");
        Entry entry = entries.get(pluginId);
        if (entry == null) throw new IllegalArgumentException("unknown dynamic plugin: " + pluginId);
        return entry;
    }

    private DynamicPluginStatus executeAuthorizedManagement(
            DynamicPluginManagementRequest request,
            DynamicPluginManagementOperation managementOperation,
            String operation, String pluginId,
            CheckedStatusAction action,
            StatusSupplier provisional) throws Exception {
        Objects.requireNonNull(request, "management request");
        Objects.requireNonNull(managementOperation, "management operation");
        try {
            if (!request.pluginId().equals(pluginId)) {
                throw new SecurityException("management request target does not match plugin id");
            }
            if (!request.confirmed()) {
                throw new SecurityException("dynamic plugin management requires explicit confirmation");
            }
            managementAuthorizer.authorize(request, managementOperation);
        } catch (RuntimeException denied) {
            recordManagementAudit(request, managementOperation, pluginId,
                    DynamicPluginManagementAudit.Outcome.DENIED, denied);
            throw denied;
        }

        boolean[] invoked = {false};
        CheckedStatusAction audited = () -> {
            invoked[0] = true;
            try {
                DynamicPluginStatus result = action.run();
                recordManagementAudit(request, managementOperation, pluginId,
                        DynamicPluginManagementAudit.Outcome.SUCCEEDED, null);
                return result;
            } catch (Exception failure) {
                recordManagementAudit(request, managementOperation, pluginId,
                        DynamicPluginManagementAudit.Outcome.FAILED, failure);
                throw failure;
            }
        };
        try {
            return executeManagement(operation, pluginId, request.requestId(),
                    managementOperation + ":" + pluginId, audited, provisional);
        } catch (Exception failure) {
            if (!invoked[0]) {
                recordManagementAudit(request, managementOperation, pluginId,
                        DynamicPluginManagementAudit.Outcome.FAILED, failure);
            }
            throw failure;
        }
    }

    private void recordManagementAudit(DynamicPluginManagementRequest request,
                                       DynamicPluginManagementOperation operation,
                                       String pluginId,
                                       DynamicPluginManagementAudit.Outcome outcome,
                                       Throwable failure) {
        String failureType = failure == null ? "" : failure.getClass().getSimpleName();
        managementAudit.addLast(new DynamicPluginManagementAudit(
                System.currentTimeMillis(), request.requestId(), request.callerId(), operation,
                pluginId, outcome, failureType, reconciliationVersion));
        while (managementAudit.size() > MAX_MANAGEMENT_AUDIT_HISTORY) {
            managementAudit.removeFirst();
        }
    }

    private DynamicPluginStatus executeManagement(String operation, String pluginId,
                                                  CheckedStatusAction action,
                                                  StatusSupplier provisional) throws Exception {
        return executeManagement(operation, pluginId, null, null, action, provisional);
    }

    private DynamicPluginStatus executeManagement(String operation, String pluginId,
                                                  String requestId, String requestOperation,
                                                  CheckedStatusAction action,
                                                  StatusSupplier provisional) throws Exception {
        if (deliveringRuntimeEvent) {
            DynamicPluginStatus status = provisional.get();
            enqueueManagement(operation, pluginId, requestId, requestOperation, action);
            return status;
        }
        managementDepth++;
        try {
            return action.run();
        } finally {
            if (managementDepth == 1) drainManagementQueue();
            managementDepth--;
        }
    }

    private void enqueueManagement(String operation, String pluginId,
                                   String requestId, String requestOperation,
                                   CheckedStatusAction action) throws PluginLoadException {
        if (requestId != null) {
            for (QueuedManagementOperation pending : pendingManagementOperations) {
                if (!requestId.equals(pending.requestId())) continue;
                if (Objects.equals(requestOperation, pending.requestOperation())) return;
                throw new IllegalArgumentException("request id already queued for "
                        + pending.requestOperation());
            }
        }
        if (pendingManagementOperations.size() >= MAX_PENDING_MANAGEMENT_OPERATIONS) {
            throw new PluginLoadException("dynamic plugin management queue limit reached");
        }
        pendingManagementOperations.addLast(
                new QueuedManagementOperation(operation, pluginId, requestId,
                        requestOperation, action));
        queuedManagementOperations++;
    }

    private void drainManagementQueue() {
        int processed = 0;
        while (!pendingManagementOperations.isEmpty()) {
            if (++processed > MAX_PENDING_MANAGEMENT_OPERATIONS) {
                queuedManagementFailures += pendingManagementOperations.size();
                pendingManagementOperations.clear();
                break;
            }
            QueuedManagementOperation queued = pendingManagementOperations.removeFirst();
            try {
                queued.action().run();
                deliverRuntimeEvent(new DynamicQueuedManagementEvent(
                        System.currentTimeMillis(), queued.operation(), queued.pluginId(),
                        true, "", reconciliationVersion));
            } catch (Exception failure) {
                queuedManagementFailures++;
                deliverRuntimeEvent(new DynamicQueuedManagementEvent(
                        System.currentTimeMillis(), queued.operation(), queued.pluginId(),
                        false, failure.getClass().getSimpleName(), reconciliationVersion));
            }
        }
    }

    private boolean handleRetryableFailure(Entry entry, Exception failure) {
        if (!isExplicitlyRetryable(failure) || entry.cleanupFailed || closed
                || entries.get(entry.descriptor.id()) != entry) {
            return false;
        }
        if (entry.retryStartedNanos == 0) entry.retryStartedNanos = System.nanoTime();
        int nextAttempt = entry.automaticRetryAttempts + 1;
        if (nextAttempt > retryPolicy.maxRetries()) {
            markRetryExhausted(entry);
            return true;
        }
        Duration delay = retryPolicy.delayForAttempt(nextAttempt);
        long elapsed = Math.max(0, System.nanoTime() - entry.retryStartedNanos);
        long totalNanos = retryPolicy.totalTimeout().toNanos();
        if (elapsed >= totalNanos || delay.toNanos() > totalNanos - elapsed) {
            markRetryExhausted(entry);
            return true;
        }
        if (entry.retryTask != null && !entry.retryTask.isDone()) return true;
        long delayMillis = Math.max(1, delay.toMillis());
        entry.nextRetryAtMillis = System.currentTimeMillis() + delayMillis;
        entry.reason = "retry-scheduled";
        entry.reasonCode = DynamicPluginReasonCode.RETRY_SCHEDULED;
        entry.lastTransitionVersion = reconciliationVersion;
        publish(entry, entry.state);
        entry.retryTask = retryExecutor.schedule(
                () -> runAutomaticRetry(entry), delayMillis, TimeUnit.MILLISECONDS);
        return true;
    }

    private synchronized void runAutomaticRetry(Entry entry) {
        managementDepth++;
        try {
            entry.retryTask = null;
            entry.nextRetryAtMillis = 0;
            if (closed || entries.get(entry.descriptor.id()) != entry
                    || entry.state != DynamicPluginState.FAILED || entry.cleanupFailed) {
                return;
            }
            if (entry.retryStartedNanos > 0
                    && Math.max(0, System.nanoTime() - entry.retryStartedNanos)
                    >= retryPolicy.totalTimeout().toNanos()) {
                markRetryExhausted(entry);
                return;
            }
            entry.automaticRetryAttempts++;
            automaticRetryAttempts++;
            entry.trigger = DynamicPluginTrigger.AUTOMATIC_RETRY;
            setState(entry, DynamicPluginState.DISCOVERED, "automatic-retry");
            try {
                reconcile();
                if (entry.state == DynamicPluginState.ACTIVE) automaticRetrySuccesses++;
            } catch (Exception failure) {
                handleRetryableFailure(entry, failure);
            }
        } finally {
            if (managementDepth == 1 && !closed) drainManagementQueue();
            managementDepth--;
        }
    }

    private void markRetryExhausted(Entry entry) {
        cancelAutomaticRetry(entry);
        if (entry.reasonCode != DynamicPluginReasonCode.RETRY_EXHAUSTED) {
            automaticRetryExhausted++;
        }
        entry.reason = "retry-exhausted";
        entry.reasonCode = DynamicPluginReasonCode.RETRY_EXHAUSTED;
        entry.lastTransitionVersion = reconciliationVersion;
        publish(entry, entry.state);
    }

    private void cancelAutomaticRetry(Entry entry) {
        ScheduledFuture<?> task = entry.retryTask;
        entry.retryTask = null;
        entry.nextRetryAtMillis = 0;
        if (task != null) task.cancel(false);
    }

    private static void resetRetryWindow(Entry entry) {
        entry.automaticRetryAttempts = 0;
        entry.retryStartedNanos = 0;
        entry.nextRetryAtMillis = 0;
    }

    private static boolean isExplicitlyRetryable(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof RetryablePluginException) return true;
            if (current instanceof SecurityException || current instanceof IllegalArgumentException) return false;
        }
        return false;
    }

    private static void rejectCleanupFailed(Entry entry, String operation) throws PluginLoadException {
        if (entry.cleanupFailed) {
            throw new PluginLoadException("cannot " + operation + " dynamic plugin '"
                    + entry.descriptor.id()
                    + "' after cleanup failure; explicit force isolation is required");
        }
    }

    private DynamicPluginStatus status(Entry entry) {
        return status(entry, capabilities());
    }

    private DynamicPluginStatus status(Entry entry, CapabilityRegistry registry) {
        return new DynamicPluginStatus(entry.descriptor.id(), entry.descriptor.version(), entry.state,
                entry.reason, List.copyOf(entry.manifest.offers()), List.copyOf(entry.manifest.requirements()),
                entry.inFlight, entry.activationGeneration, entry.source,
                entry.lastTransitionVersion, entry.failureType,
                entry.reasonCode, entry.trigger, bindings(entry, registry),
                entry.automaticRetryAttempts, entry.nextRetryAtMillis);
    }

    private List<CapabilityBinding> bindings(Entry entry, CapabilityRegistry registry) {
        ServiceScope consumerScope = resolveScope(entry.descriptor);
        return entry.manifest.requirements().stream().map(requirement -> {
            CapabilityRegistry bindingRegistry;
            List<CapabilityProvider> candidates;
            if (requirement.key().contract() == LegacyPluginPresence.class) {
                candidates = entries.values().stream()
                        .filter(provider -> provider.state == DynamicPluginState.ACTIVE)
                        .filter(provider -> isVisible(resolveScope(provider.descriptor), consumerScope))
                        .flatMap(provider -> provider.manifest.offers().stream()
                                .filter(offer -> matchesKey(requirement, offer))
                                .filter(offer -> CapabilityVersion.matches(offer.version(),
                                        requirement.versionConstraint()))
                                .map(offer -> new CapabilityProvider(provider.descriptor.id(),
                                        provider.descriptor.version(), offer,
                                        provider.activationGeneration, resolveScope(provider.descriptor))))
                        .toList();
                bindingRegistry = new CapabilityRegistry(capabilitySnapshotVersion,
                        candidates.isEmpty() ? Map.of() : Map.of(requirement.key(), candidates));
            } else {
                candidates = registry.candidates(requirement, consumerScope);
                bindingRegistry = registry;
            }
            if (candidates.isEmpty()) {
                List<CapabilityProvider> incompatible = requirement.key().contract() == LegacyPluginPresence.class
                        ? List.of() : registry.candidatesIgnoringVersion(requirement, consumerScope);
                CapabilityBindingState state = requirement.kind() == RequirementKind.REQUIRED
                        ? CapabilityBindingState.MISSING : CapabilityBindingState.OPTIONAL_UNAVAILABLE;
                return new CapabilityBinding(requirement, state, incompatible);
            }
            try {
                List<CapabilityProvider> selected = bindingRegistry.select(requirement,
                        runtimeConfig.preferencesFor(requirement.key()), consumerScope);
                return new CapabilityBinding(requirement, CapabilityBindingState.BOUND, selected);
            } catch (IllegalStateException ambiguity) {
                return new CapabilityBinding(requirement, CapabilityBindingState.AMBIGUOUS, candidates);
            }
        }).toList();
    }

    private void setState(Entry entry, DynamicPluginState state, String reason) {
        if (!entry.state.canTransitionTo(state)) {
            throw new IllegalStateException("illegal dynamic plugin state transition for '"
                    + entry.descriptor.id() + "': " + entry.state + " -> " + state);
        }
        DynamicPluginState previous = entry.state;
        entry.state = state;
        entry.reason = reason == null ? "" : reason;
        entry.reasonCode = reasonCode(previous, state, entry.reason);
        entry.lastTransitionVersion = reconciliationVersion;
        if (state != DynamicPluginState.FAILED) entry.failureType = "";
        publish(entry, state);
    }

    private static DynamicPluginReasonCode reasonCode(DynamicPluginState previous,
                                                      DynamicPluginState state,
                                                      String reason) {
        if (state == DynamicPluginState.FAILED) {
            if (reason.equals("replacement-restore-failed")) {
                return DynamicPluginReasonCode.REPLACEMENT_RESTORE_FAILED;
            }
            return previous == DynamicPluginState.ACTIVATING
                    ? DynamicPluginReasonCode.ACTIVATION_FAILED
                    : DynamicPluginReasonCode.DEACTIVATION_FAILED;
        }
        if (reason.startsWith("missing-capability:")) return DynamicPluginReasonCode.MISSING_CAPABILITY;
        if (reason.startsWith("ambiguous-capability:")) {
            return DynamicPluginReasonCode.AMBIGUOUS_CAPABILITY;
        }
        if (reason.startsWith("dependency-cycle:")) return DynamicPluginReasonCode.DEPENDENCY_CYCLE;
        return switch (reason) {
            case "static-plugin" -> DynamicPluginReasonCode.STATIC_ADOPTED;
            case "optional-capability-changed" -> DynamicPluginReasonCode.OPTIONAL_CAPABILITY_CHANGED;
            case "provider-detached" -> DynamicPluginReasonCode.PROVIDER_DETACHED;
            case "provider-replaced" -> DynamicPluginReasonCode.PROVIDER_REPLACED;
            case "detached" -> DynamicPluginReasonCode.DETACHED;
            case "replacement", "replaced", "replacement-failed",
                    "restoring-after-replacement-failure" -> DynamicPluginReasonCode.REPLACEMENT;
            case "retry", "retry-cleanup" -> DynamicPluginReasonCode.RETRY;
            case "runtime-closed" -> DynamicPluginReasonCode.RUNTIME_CLOSED;
            case "forced-isolation" -> DynamicPluginReasonCode.FORCED_ISOLATION;
            default -> DynamicPluginReasonCode.NONE;
        };
    }

    private void publish(Entry entry, DynamicPluginState state) {
        deliverRuntimeEvent(new DynamicPluginLifecycleEvent(System.currentTimeMillis(),
                entry.descriptor.id(), state, entry.reason, reconciliationVersion));
    }

    private void publishCapabilities(Entry entry, boolean available) {
        List<CapabilityOffer> published = entry.manifest.offers().stream()
                .filter(offer -> offer.key().contract() != LegacyPluginPresence.class).toList();
        if (published.isEmpty()) return;
        capabilitySnapshotVersion++;
        for (CapabilityOffer offer : published) {
            deliverRuntimeEvent(new DynamicCapabilityEvent(System.currentTimeMillis(),
                    entry.descriptor.id(), offer.key(), offer.version(),
                    entry.activationGeneration, available, reconciliationVersion,
                    capabilitySnapshotVersion));
        }
        if (!children.isEmpty()) {
            notifyChildren(capabilities(), published.stream().map(CapabilityOffer::key)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet()));
        }
    }

    private void prepareChildrenForRemoval(Entry entry) throws Exception {
        if (children.isEmpty()) return;
        CapabilityRegistry current = capabilities();
        CapabilityRegistry withoutEntry = capabilitiesExcluding(entry);
        Set<CapabilityKey> changedKeys = entry.manifest.offers().stream()
                .map(CapabilityOffer::key)
                .filter(key -> key.contract() != LegacyPluginPresence.class)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<DynamicPluginManager> updated = new ArrayList<>();
        try {
            for (DynamicPluginManager child : List.copyOf(children)) {
                child.updateInheritedCapabilities(withoutEntry, changedKeys, true);
                updated.add(child);
            }
        } catch (Exception failure) {
            for (DynamicPluginManager child : updated) {
                try { child.updateInheritedCapabilities(current, changedKeys, false); }
                catch (Exception restoreFailure) { failure.addSuppressed(restoreFailure); }
            }
            throw failure;
        }
    }

    private void notifyChildren(CapabilityRegistry snapshot, Set<CapabilityKey> changedKeys) {
        for (DynamicPluginManager child : List.copyOf(children)) {
            try {
                child.updateInheritedCapabilities(snapshot, changedKeys, false);
            } catch (Exception ignored) {
                // Child state retains the typed activation or cleanup failure for diagnosis.
            }
        }
    }

    private synchronized void updateInheritedCapabilities(CapabilityRegistry snapshot,
                                                          Set<CapabilityKey> changedKeys,
                                                          boolean failOnReconcileError)
            throws Exception {
        if (closed) return;
        CapabilityRegistry previous = inheritedCapabilities;
        inheritedCapabilities = Objects.requireNonNull(snapshot, "parent capability snapshot");
        capabilitySnapshotVersion = Math.max(capabilitySnapshotVersion + 1,
                snapshot.snapshotVersion());
        boolean locallyAffected = hasMatchingRequirement(changedKeys);
        try {
            if (locallyAffected) reconcile();
            notifyChildren(capabilities(), changedKeys);
        } catch (Exception failure) {
            if (!failOnReconcileError) return;
            inheritedCapabilities = previous;
            capabilitySnapshotVersion++;
            try {
                if (locallyAffected) reconcile();
                notifyChildren(capabilities(), changedKeys);
            } catch (Exception restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        }
    }

    private boolean hasMatchingRequirement(Set<CapabilityKey> changedKeys) {
        if (changedKeys == null || changedKeys.isEmpty()) return false;
        return entries.values().stream().flatMap(entry ->
                        entry.manifest.requirements().stream())
                .anyMatch(requirement -> changedKeys.stream().anyMatch(changed ->
                        requirement.key().contract() == changed.contract()
                                && ((requirement.selection() != SelectionPolicy.EXACT_QUALIFIER
                                && requirement.key().qualifier().isBlank())
                                || requirement.key().qualifier().equals(changed.qualifier()))));
    }

    private void deliverRuntimeEvent(Object event) {
        boolean previous = deliveringRuntimeEvent;
        deliveringRuntimeEvent = true;
        try {
            events.publish(event);
        } finally {
            deliveringRuntimeEvent = previous;
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("dynamic plugin manager is closed");
    }

    private void ensureDynamicOperationsEnabled() {
        if (!runtimeConfig.enabled()) {
            throw new IllegalStateException("dynamic plugin operations are disabled for this Profile");
        }
    }

    private DynamicPluginStatus cached(String requestId, String operation) {
        if (requestId == null || requestId.isBlank()) return null;
        RequestResult prior = requests.get(requestId);
        if (prior == null) return null;
        if (!prior.operation.equals(operation)) {
            throw new IllegalArgumentException("request id already used for " + prior.operation);
        }
        return prior.status;
    }

    private void remember(String requestId, String operation, DynamicPluginStatus result) {
        if (requestId != null && !requestId.isBlank()) {
            requests.putIfAbsent(requestId, new RequestResult(operation, result));
            while (requests.size() > MAX_REQUEST_HISTORY) requests.pollFirstEntry();
        }
    }

    private static String safeMessage(Throwable failure) {
        return com.codepilot.security.SensitiveText.error(failure);
    }

    private static final class Entry {
        private final CodePilotPlugin plugin;
        private final PluginDescriptor descriptor;
        private final CapabilityManifest manifest;
        private final Object config;
        private DynamicPluginState state;
        private String reason = "";
        private long activationGeneration;
        private Map<CapabilityKey, String> requiredBindings = Map.of();
        private Map<CapabilityKey, String> optionalBindings = Map.of();
        private final DynamicPluginSource source;
        private long lastTransitionVersion;
        private String failureType = "";
        private DynamicPluginReasonCode reasonCode = DynamicPluginReasonCode.NONE;
        private DynamicPluginTrigger trigger;
        private PluginContext context;
        private CompositeRegistration registration;
        private int inFlight;
        private final IdentityHashMap<Thread, Integer> leaseOwners = new IdentityHashMap<>();
        private boolean cleanupFailed;
        private int automaticRetryAttempts;
        private long retryStartedNanos;
        private long nextRetryAtMillis;
        private ScheduledFuture<?> retryTask;
        private String cancellationFailureType = "";
        private String cancellationFailureReason = "";
        private Set<CapabilityKey> registeredCapabilities = Set.of();
        private Set<String> resolvedServices = Set.of();

        private final boolean external;

        private Entry(CodePilotPlugin plugin, PluginDescriptor descriptor,
                       CapabilityManifest manifest, Object config) {
            this(plugin, descriptor, manifest, config, DynamicPluginSource.HOST_INSTANCE, false);
        }

        private Entry(CodePilotPlugin plugin, PluginDescriptor descriptor,
                      CapabilityManifest manifest, Object config,
                      DynamicPluginSource source) {
            this(plugin, descriptor, manifest, config, source, false);
        }

        private Entry(CodePilotPlugin plugin, PluginDescriptor descriptor,
                       CapabilityManifest manifest, Object config,
                       DynamicPluginSource source, boolean external) {
            this.plugin = plugin;
            this.descriptor = descriptor;
            this.manifest = manifest;
            this.config = config;
            this.source = Objects.requireNonNull(source, "plugin source");
            this.trigger = source == DynamicPluginSource.STATIC_RUNTIME
                    ? DynamicPluginTrigger.STATIC_ADOPTION : DynamicPluginTrigger.ATTACH;
            this.external = external;
            this.state = DynamicPluginState.DISCOVERED;
        }
    }

    private record RequestResult(String operation, DynamicPluginStatus status) { }

    record InitialPlugin(CodePilotPlugin plugin, PluginDescriptor descriptor,
                         CapabilityManifest manifest, Object config) {
        InitialPlugin {
            Objects.requireNonNull(plugin, "plugin");
            Objects.requireNonNull(descriptor, "plugin descriptor");
            Objects.requireNonNull(manifest, "capability manifest");
        }
    }

    private record DescendantImpact(List<String> staticConsumers,
                                    List<String> blockingConsumers) {
        private DescendantImpact {
            staticConsumers = List.copyOf(staticConsumers);
            blockingConsumers = List.copyOf(blockingConsumers);
        }

        private static DescendantImpact empty() {
            return new DescendantImpact(List.of(), List.of());
        }

        private DescendantImpact merge(DescendantImpact other) {
            List<String> staticMerged = new ArrayList<>(staticConsumers);
            staticMerged.addAll(other.staticConsumers);
            List<String> blockingMerged = new ArrayList<>(blockingConsumers);
            blockingMerged.addAll(other.blockingConsumers);
            return new DescendantImpact(staticMerged, blockingMerged);
        }
    }

    private record QueuedManagementOperation(String operation, String pluginId,
                                             String requestId, String requestOperation,
                                             CheckedStatusAction action) { }

    @FunctionalInterface
    private interface CheckedStatusAction {
        DynamicPluginStatus run() throws Exception;
    }

    @FunctionalInterface
    private interface StatusSupplier {
        DynamicPluginStatus get() throws Exception;
    }

    private static final class ReconciliationLimitException extends PluginLoadException {
        private ReconciliationLimitException(String message) {
            super(message);
        }
    }

    private static final class Lease<T> implements CapabilityLease<T> {
        private final T service;
        private final Entry provider;
        private final long generation;
        private final DynamicPluginManager manager;
        private boolean closed;

        private Lease(T service, Entry provider, long generation, DynamicPluginManager manager) {
            this.service = service;
            this.provider = provider;
            this.generation = generation;
            this.manager = manager;
        }

        @Override public T service() { return service; }

        @Override public long generation() { return generation; }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            manager.release(provider);
        }
    }

    public record DynamicPluginLifecycleEvent(long time, String pluginId,
                                              DynamicPluginState state, String reason,
                                              long reconciliationVersion) { }

    public record DynamicCapabilityEvent(long time, String pluginId, CapabilityKey key,
                                         String version, long activationGeneration,
                                         boolean available, long reconciliationVersion,
                                         long capabilitySnapshotVersion) { }

    public record DynamicQueuedManagementEvent(long time, String operation, String pluginId,
                                               boolean success, String failureType,
                                               long reconciliationVersion) { }
}
