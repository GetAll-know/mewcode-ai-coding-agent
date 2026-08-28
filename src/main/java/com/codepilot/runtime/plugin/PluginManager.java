package com.codepilot.runtime.plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;

/** Discovers, validates, mounts and reversibly stops trusted classpath plugins. */
public final class PluginManager implements AutoCloseable {
    private final ServiceRegistry services;
    private final RuntimeEventBus events;
    private final ServiceScope scope;
    private final DynamicPluginManager dynamicPlugins;
    private final LinkedHashMap<String, MutableStatus> statuses = new LinkedHashMap<>();
    private final LinkedHashMap<String, PluginDescriptor> descriptors = new LinkedHashMap<>();
    private final LinkedHashMap<String, CapabilityManifest> manifests = new LinkedHashMap<>();
    private final List<MountedPlugin> mounted = new ArrayList<>();
    private boolean closed;

    public PluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope) {
        this(services, events, scope, DynamicPluginRuntimeConfig.defaults());
    }

    public PluginManager(ServiceRegistry services, RuntimeEventBus events, ServiceScope scope,
                         DynamicPluginRuntimeConfig runtimeConfig) {
        this.services = Objects.requireNonNull(services, "services");
        this.events = Objects.requireNonNull(events, "events");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.dynamicPlugins = new DynamicPluginManager(services, events, scope,
                Objects.requireNonNull(runtimeConfig, "dynamic plugin runtime config"));
    }

    public DynamicPluginManager dynamicPlugins() { return dynamicPlugins; }

    /** Loads explicit built-ins followed by trusted ServiceLoader providers. */
    public static List<CodePilotPlugin> discover(
            Collection<? extends CodePilotPlugin> builtins, ClassLoader classLoader) {
        ArrayList<CodePilotPlugin> result = new ArrayList<>();
        if (builtins != null) result.addAll(builtins);
        ClassLoader loader = classLoader == null
                ? Thread.currentThread().getContextClassLoader() : classLoader;
        ServiceLoader.load(CodePilotPlugin.class, loader).forEach(result::add);
        return List.copyOf(result);
    }

    public synchronized void mountAll(Collection<? extends CodePilotPlugin> plugins)
            throws PluginLoadException {
        mountAll(plugins, Map.of());
    }

    public synchronized void mountAll(
            Collection<? extends CodePilotPlugin> plugins, Map<String, ?> configs)
            throws PluginLoadException {
        if (closed) throw new IllegalStateException("plugin manager is closed");
        if (!mounted.isEmpty()) throw new IllegalStateException("plugins are already mounted");
        LinkedHashMap<String, CodePilotPlugin> byId = indexPlugins(plugins, configs);
        validateDependencies(byId);
        Map<String, ServiceScope> mountScopes = resolveMountScopes(byId.keySet());
        validateDependencyScopes(mountScopes);
        Map<String, Set<String>> dependencies = resolveCapabilityDependencies(byId, mountScopes);
        List<String> ordered = topologicalOrder(byId, dependencies);
        ordered.forEach(id -> setState(id, PluginState.VALIDATED, ""));

        ordered.forEach(id -> setState(id, PluginState.MOUNTING, ""));
        List<DynamicPluginManager.InitialPlugin> initial = ordered.stream()
                .map(id -> new DynamicPluginManager.InitialPlugin(byId.get(id), descriptors.get(id),
                        manifests.get(id), configs == null ? null : configs.get(id)))
                .toList();
        try {
            List<DynamicPluginStatus> results = dynamicPlugins.mountInitial(initial);
            for (DynamicPluginStatus result : results) {
                if (result.state() != DynamicPluginState.ACTIVE) {
                    throw new PluginLoadException("initial plugin '" + result.id()
                            + "' did not reach ACTIVE: " + result.reason());
                }
                mounted.add(new MountedPlugin(result.id(), Registration.noop()));
                setState(result.id(), PluginState.ACTIVE, "");
            }
        } catch (Exception failure) {
            String failedId = dynamicPlugins.snapshot().plugins().values().stream()
                    .filter(status -> status.state() == DynamicPluginState.FAILED)
                    .map(DynamicPluginStatus::id).findFirst().orElse(ordered.isEmpty()
                            ? "startup" : ordered.getLast());
            if (statuses.containsKey(failedId)) setState(failedId, PluginState.FAILED, message(failure));
            rollbackMounted(failure);
            Throwable cause = failure instanceof PluginLoadException && failure.getCause() != null
                    ? failure.getCause() : failure;
            if (cause != failure) {
                for (Throwable suppressed : failure.getSuppressed()) cause.addSuppressed(suppressed);
            }
            throw new PluginLoadException("failed to mount plugin '" + failedId + "'", cause);
        }
    }

    private Map<String, ServiceScope> resolveMountScopes(Collection<String> plugins) {
        LinkedHashMap<String, ServiceScope> resolved = new LinkedHashMap<>();
        for (String id : plugins) {
            PluginDescriptor descriptor = descriptors.get(id);
            ServiceScope current = scope;
            while (current != null
                    && !descriptor.scopeSupport().contains(current.type())) {
                current = current.parent();
            }
            if (current == null) throw new IllegalArgumentException("plugin '"
                    + id + "' does not support scope " + scope.type()
                    + " or any visible parent scope");
            resolved.put(id, current);
        }
        return Map.copyOf(resolved);
    }

    private void validateDependencyScopes(Map<String, ServiceScope> mountScopes) {
        for (PluginDescriptor descriptor : descriptors.values()) {
            ServiceScope consumer = mountScopes.get(descriptor.id());
            for (String dependency : descriptor.requires()) {
                String dependencyId = dependencyId(dependency);
                ServiceScope provider = mountScopes.get(dependencyId);
                if (provider != null && provider.type().ordinal() > consumer.type().ordinal()) {
                    throw new IllegalArgumentException("plugin '" + descriptor.id()
                            + "' at " + consumer.type() + " cannot depend on narrower plugin '"
                            + dependencyId + "' at " + provider.type());
                }
            }
        }
    }

    private static String dependencyId(String value) {
        int separator = value.lastIndexOf('@');
        return separator < 1 ? value : value.substring(0, separator);
    }

    public synchronized Map<String, PluginStatus> statuses() {
        LinkedHashMap<String, PluginStatus> result = new LinkedHashMap<>();
        statuses.forEach((id, status) -> result.put(id,
                new PluginStatus(status.state, status.failureReason)));
        return Collections.unmodifiableMap(result);
    }

    public synchronized List<String> activePluginIds() {
        return mounted.stream().map(MountedPlugin::id).toList();
    }

    public synchronized Map<String, PluginDescriptor> descriptors() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(descriptors));
    }

    @Override
    public synchronized void close() throws Exception {
        if (closed) return;
        closed = true;
        for (int index = mounted.size() - 1; index >= 0; index--)
            setState(mounted.get(index).id, PluginState.STOPPING, "");
        Exception failure = null;
        try { dynamicPlugins.close(); }
        catch (Exception closeFailure) { failure = closeFailure; }
        for (int index = mounted.size() - 1; index >= 0; index--)
            setState(mounted.get(index).id, PluginState.STOPPED, "");
        mounted.clear();
        if (failure != null) throw failure;
    }

    private LinkedHashMap<String, CodePilotPlugin> indexPlugins(
            Collection<? extends CodePilotPlugin> plugins, Map<String, ?> configs)
            throws PluginLoadException {
        LinkedHashMap<String, CodePilotPlugin> result = new LinkedHashMap<>();
        if (plugins == null) return result;
        for (CodePilotPlugin plugin : plugins) {
            if (plugin == null) throw new PluginLoadException("plugin collection contains null");
            PluginDescriptor descriptor = Objects.requireNonNull(
                    plugin.descriptor(), "plugin descriptor");
            CodePilotPlugin existing = result.putIfAbsent(descriptor.id(), plugin);
            if (existing != null) {
                throw new PluginLoadException("duplicate plugin id '" + descriptor.id()
                        + "' from sources '" + source(existing) + "' and '" + source(plugin) + "'");
            }
            descriptors.put(descriptor.id(), descriptor);
            manifests.put(descriptor.id(), resolveManifest(plugin, descriptor,
                    configs == null ? null : configs.get(descriptor.id())));
            setState(descriptor.id(), PluginState.DISCOVERED, "");
        }
        return result;
    }

    private static CapabilityManifest resolveManifest(CodePilotPlugin plugin,
                                                      PluginDescriptor descriptor,
                                                      Object config) {
        try {
            if (plugin.getClass().getMethod("capabilities", Object.class).getDeclaringClass()
                    != CodePilotPlugin.class) {
                return Objects.requireNonNull(plugin.capabilities(config), "capability manifest");
            }
            if (plugin.getClass().getMethod("capabilities").getDeclaringClass()
                    == CodePilotPlugin.class) {
                return CapabilityManifest.legacy(descriptor);
            }
        } catch (NoSuchMethodException impossible) {
            throw new IllegalStateException("plugin capability contract is unavailable", impossible);
        }
        return Objects.requireNonNull(plugin.capabilities(), "capability manifest");
    }

    private void validateDependencies(Map<String, CodePilotPlugin> plugins)
            throws PluginLoadException {
        for (PluginDescriptor descriptor : descriptors.values()) {
            for (String dependencyValue : descriptor.requires()) {
                PluginDependencySpec dependency = PluginDependencySpec.parse(dependencyValue);
                CodePilotPlugin target = plugins.get(dependency.id());
                if (target == null) {
                    setState(descriptor.id(), PluginState.FAILED,
                            "missing required plugin: " + dependency.id());
                    throw new PluginLoadException("plugin '" + descriptor.id()
                            + "' -> missing required plugin '" + dependency.id() + "'");
                }
                validateVersion(descriptor, descriptors.get(dependency.id()), dependency);
            }
            for (String dependencyValue : descriptor.optional()) {
                PluginDependencySpec dependency = PluginDependencySpec.parse(dependencyValue);
                CodePilotPlugin target = plugins.get(dependency.id());
                if (target != null) validateVersion(descriptor, descriptors.get(dependency.id()), dependency);
            }
        }
    }

    private Map<String, Set<String>> resolveCapabilityDependencies(
            Map<String, CodePilotPlugin> plugins,
            Map<String, ServiceScope> mountScopes) throws PluginLoadException {
        LinkedHashMap<String, Set<String>> result = new LinkedHashMap<>();
        LinkedHashMap<CapabilityKey, List<CapabilityProvider>> providers = new LinkedHashMap<>();
        for (String pluginId : plugins.keySet()) {
            PluginDescriptor descriptor = descriptors.get(pluginId);
            for (CapabilityOffer offer : manifests.get(pluginId).offers()) {
                providers.computeIfAbsent(offer.key(), ignored -> new ArrayList<>()).add(
                        new CapabilityProvider(pluginId, descriptor.version(), offer, 1,
                                mountScopes.get(pluginId)));
            }
        }
        for (String pluginId : plugins.keySet()) {
            LinkedHashSet<String> dependencies = new LinkedHashSet<>();
            PluginDescriptor descriptor = descriptors.get(pluginId);
            for (String required : descriptor.requires()) {
                dependencies.add(PluginDependencySpec.parse(required).id());
            }
            for (String optionalValue : descriptor.optional()) {
                String optional = PluginDependencySpec.parse(optionalValue).id();
                if (plugins.containsKey(optional)) dependencies.add(optional);
            }
            for (CapabilityRequirement requirement : manifests.get(pluginId).requirements()) {
                if (requirement.key().contract() == LegacyPluginPresence.class) continue;
                CapabilityRegistry available = registryWithout(providers, pluginId);
                if (requirement.kind() == RequirementKind.OPTIONAL) {
                    available.candidates(requirement, mountScopes.get(pluginId)).stream()
                            .map(CapabilityProvider::pluginId).forEach(dependencies::add);
                    continue;
                }
                List<CapabilityProvider> selected;
                try {
                    selected = available.select(requirement, List.of(), mountScopes.get(pluginId));
                } catch (IllegalStateException ambiguity) {
                    String reason = "ambiguous required capability: "
                            + requirement.key().displayName();
                    setState(pluginId, PluginState.FAILED, reason);
                    throw new PluginLoadException("plugin '" + pluginId + "' -> " + reason,
                            ambiguity);
                }
                if (selected.isEmpty()) {
                    if (serviceAvailable(mountScopes.get(pluginId), requirement.key())) continue;
                    List<CapabilityProvider> incompatible = available.candidatesIgnoringVersion(
                            requirement, mountScopes.get(pluginId));
                    String reason = incompatible.isEmpty()
                            ? "missing required capability: " + requirement.key().displayName()
                            : "required capability version not satisfied: "
                            + requirement.key().displayName() + " requires "
                            + requirement.versionConstraint();
                    setState(pluginId, PluginState.FAILED, reason);
                    throw new PluginLoadException("plugin '" + pluginId + "' -> " + reason);
                }
                selected.stream().map(CapabilityProvider::pluginId).forEach(dependencies::add);
            }
            result.put(pluginId, Collections.unmodifiableSet(
                    new LinkedHashSet<>(dependencies)));
        }
        return Map.copyOf(result);
    }

    private static CapabilityRegistry registryWithout(
            Map<CapabilityKey, List<CapabilityProvider>> providers, String excludedPluginId) {
        LinkedHashMap<CapabilityKey, List<CapabilityProvider>> filtered = new LinkedHashMap<>();
        providers.forEach((key, values) -> {
            List<CapabilityProvider> remaining = values.stream()
                    .filter(provider -> !provider.pluginId().equals(excludedPluginId)).toList();
            if (!remaining.isEmpty()) filtered.put(key, remaining);
        });
        return new CapabilityRegistry(0, filtered);
    }

    private boolean serviceAvailable(ServiceScope consumerScope, CapabilityKey key) {
        return key.qualifier().isBlank()
                ? services.findSingleton(consumerScope, key.contract()).isPresent()
                : services.findProvider(consumerScope, key.contract(), key.qualifier()).isPresent();
    }

    private List<String> topologicalOrder(Map<String, CodePilotPlugin> plugins,
                                          Map<String, Set<String>> dependencies)
            throws PluginLoadException {
        ArrayList<String> ordered = new ArrayList<>();
        Map<String, Visit> visits = new LinkedHashMap<>();
        ArrayList<String> path = new ArrayList<>();
        for (String id : plugins.keySet()) visit(id, plugins, dependencies, visits, path, ordered);
        return ordered;
    }

    private void visit(String id, Map<String, CodePilotPlugin> plugins,
                       Map<String, Set<String>> dependencies,
                       Map<String, Visit> visits, List<String> path,
                       List<String> ordered) throws PluginLoadException {
        Visit state = visits.get(id);
        if (state == Visit.DONE) return;
        if (state == Visit.VISITING) {
            int start = path.indexOf(id);
            List<String> cycle = new ArrayList<>(path.subList(Math.max(0, start), path.size()));
            cycle.add(id);
            cycle.forEach(pluginId -> setState(pluginId, PluginState.FAILED,
                    "dependency cycle: " + String.join(" -> ", cycle)));
            throw new PluginLoadException("plugin dependency cycle: "
                    + String.join(" -> ", cycle));
        }
        visits.put(id, Visit.VISITING);
        path.add(id);
        for (String dependency : dependencies.getOrDefault(id, Set.of())) {
            visit(dependency, plugins, dependencies, visits, path, ordered);
        }
        path.removeLast();
        visits.put(id, Visit.DONE);
        ordered.add(id);
    }

    private void rollbackMounted(Exception originalFailure) {
        List<String> active = dynamicPlugins.snapshot().plugins().values().stream()
                .filter(status -> status.state() == DynamicPluginState.ACTIVE)
                .map(DynamicPluginStatus::id).toList();
        active.forEach(id -> setState(id, PluginState.STOPPING, ""));
        try { dynamicPlugins.close(); }
        catch (Exception rollbackFailure) { originalFailure.addSuppressed(rollbackFailure); }
        for (String id : active) {
            if (statuses.get(id).state != PluginState.FAILED)
                setState(id, PluginState.STOPPED, "");
        }
        mounted.clear();
    }

    private void setState(String id, PluginState state, String failureReason) {
        statuses.put(id, new MutableStatus(state, failureReason));
        events.publish(new com.codepilot.telemetry.PluginLifecycleEvent(
                System.currentTimeMillis(), id, state, failureReason,
                scopeId(ScopeType.PROFILE, "profile-"), scopeId(ScopeType.AGENT, "agent-"), ""));
    }

    private String scopeId(ScopeType type, String prefix) {
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            if (current.type() == type) return current.id().startsWith(prefix)
                    ? current.id().substring(prefix.length()) : current.id();
        }
        return "";
    }

    private static String message(Throwable failure) {
        return com.codepilot.security.SensitiveText.error(failure);
    }
    private static String source(CodePilotPlugin plugin) {
        Class<?> type = plugin.getClass();
        String location;
        try {
            var codeSource = type.getProtectionDomain().getCodeSource();
            location = codeSource == null ? "unknown-location" : codeSource.getLocation().toString();
        } catch (RuntimeException ignored) { location = "unknown-location"; }
        return type.getName() + "@" + location;
    }
    private void validateVersion(PluginDescriptor consumer, PluginDescriptor target,
                                 PluginDependencySpec dependency) throws PluginLoadException {
        if (dependency.matches(target.version())) return;
        String message = "plugin '" + consumer.id() + "' -> dependency '"
                + dependency.id() + "' requires " + dependency.constraint() + " but found "
                + target.version();
        setState(consumer.id(), PluginState.FAILED, message);
        throw new PluginLoadException(message);
    }

    private enum Visit { VISITING, DONE }
    private record MountedPlugin(String id, Registration registration) { }
    private record MutableStatus(PluginState state, String failureReason) { }
}
