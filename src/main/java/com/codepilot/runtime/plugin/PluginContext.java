package com.codepilot.runtime.plugin;

import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Mount-time access to scoped services, runtime events, configuration and child scopes. */
public final class PluginContext implements AutoCloseable {
    private final PluginDescriptor descriptor;
    private final ServiceRegistry services;
    private final RuntimeEventBus events;
    private final ServiceScope scope;
    private final Object config;
    private final boolean staged;
    private final CompositeRegistration owned = new CompositeRegistration();
    private final List<DeferredRegistration> pending = new ArrayList<>();
    private final Map<Class<?>, Object> stagedSingletons = new LinkedHashMap<>();
    private final Map<Class<?>, Map<String, Object>> stagedProviders = new LinkedHashMap<>();
    private final Set<String> resolvedServices = new LinkedHashSet<>();

    PluginContext(PluginDescriptor descriptor, ServiceRegistry services,
                  RuntimeEventBus events, ServiceScope scope, Object config) {
        this(descriptor, services, events, scope, config, false);
    }

    PluginContext(PluginDescriptor descriptor, ServiceRegistry services,
                  RuntimeEventBus events, ServiceScope scope, Object config, boolean staged) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.services = Objects.requireNonNull(services, "services");
        this.events = Objects.requireNonNull(events, "events");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.config = config;
        this.staged = staged;
        if (!descriptor.scopeSupport().contains(scope.type())) {
            throw new IllegalArgumentException("plugin '" + descriptor.id()
                    + "' does not support scope " + scope.type());
        }
        if (config != null && !descriptor.configType().isInstance(config)) {
            throw new IllegalArgumentException("plugin config is not a "
                    + descriptor.configType().getName());
        }
    }

    public PluginDescriptor descriptor() { return descriptor; }
    public ServiceScope scope() { return scope; }
    public RuntimeEventBus events() { return events; }

    public <T> Optional<T> config(Class<T> type) {
        return config == null ? Optional.empty() : Optional.of(type.cast(config));
    }

    public <T> Registration registerSingleton(Class<T> type, T service) {
        if (staged) {
            validateStagedSingleton(type, service);
            stagedSingletons.put(type, service);
            DeferredRegistration registration = defer(() -> services.registerSingleton(scope, type, service));
            return registration;
        }
        return owned.add(services.registerSingleton(scope, type, service));
    }

    public <T> Registration registerProvider(Class<T> type, String name, T provider) {
        if (staged) {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("provider name is required");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(provider, "provider");
            if (!type.isInstance(provider)) throw new IllegalArgumentException(
                    "provider " + provider.getClass().getName() + " is not an instance of " + type.getName());
            Map<String, Object> values = stagedProviders.computeIfAbsent(type, ignored -> new LinkedHashMap<>());
            if (values.putIfAbsent(name, provider) != null) {
                throw new IllegalStateException("provider already registered in activation: " + type.getName() + "/" + name);
            }
            return defer(() -> services.registerProvider(scope, type, name, provider));
        }
        return owned.add(services.registerProvider(scope, type, name, provider));
    }

    public <E> Registration subscribe(Class<E> eventType, Consumer<? super E> listener) {
        if (staged) return defer(() -> events.subscribe(eventType, listener));
        return owned.add(events.subscribe(eventType, listener));
    }

    public <T> Optional<T> findSingleton(Class<T> type) {
        recordResolution("singleton", type, "");
        if (staged) {
            Object local = stagedSingletons.get(type);
            if (local != null) return Optional.of(type.cast(local));
        }
        return services.findSingleton(scope, type);
    }

    /** Allows a scoped factory to resolve services for one of its descendant scopes. */
    public <T> Optional<T> findSingletonAt(ServiceScope lookupScope, Class<T> type) {
        requireDescendantScope(lookupScope);
        recordResolution("singleton-at", type, "");
        if (staged) {
            Object local = stagedSingletons.get(type);
            if (local != null) return Optional.of(type.cast(local));
        }
        return services.findSingleton(lookupScope, type);
    }

    public <T> Optional<T> findProvider(Class<T> type, String name) {
        recordResolution("provider", type, name);
        if (staged) {
            Object local = stagedProviders.getOrDefault(type, Map.of()).get(name);
            if (local != null) return Optional.of(type.cast(local));
        }
        return services.findProvider(scope, type, name);
    }

    public <T> Map<String, T> providers(Class<T> type) {
        recordResolution("providers", type, "*");
        Map<String, T> result = new LinkedHashMap<>(services.providers(scope, type));
        if (staged) stagedProviders.getOrDefault(type, Map.of())
                .forEach((name, value) -> result.put(name, type.cast(value)));
        return Map.copyOf(result);
    }

    /** Resolves parent and local overrides as visible from a descendant scope. */
    public <T> Map<String, T> providersAt(ServiceScope lookupScope, Class<T> type) {
        requireDescendantScope(lookupScope);
        recordResolution("providers-at", type, "*");
        Map<String, T> result = new LinkedHashMap<>(services.providers(lookupScope, type));
        if (staged) stagedProviders.getOrDefault(type, Map.of())
                .forEach((name, value) -> result.put(name, type.cast(value)));
        return Map.copyOf(result);
    }

    public PluginContext child(String id, ScopeType childType) {
        return new PluginContext(descriptor, services, events,
                scope.child(id, childType), config, staged);
    }

    boolean hasCapability(CapabilityKey key) {
        if (key.qualifier().isBlank()) return findSingleton(key.contract()).isPresent();
        return findProvider(key.contract(), key.qualifier()).isPresent();
    }

    Set<CapabilityKey> stagedCapabilityKeys() {
        LinkedHashSet<CapabilityKey> result = new LinkedHashSet<>();
        stagedSingletons.keySet().forEach(type -> result.add(CapabilityKey.of(type)));
        stagedProviders.forEach((type, values) -> values.keySet().forEach(name ->
                result.add(new CapabilityKey(type, name))));
        return Set.copyOf(result);
    }

    Set<String> resolvedServiceQueries() {
        return Set.copyOf(resolvedServices);
    }

    private void recordResolution(String operation, Class<?> type, String qualifier) {
        Objects.requireNonNull(type, "type");
        String suffix = qualifier == null || qualifier.isBlank() ? "" : "/" + qualifier;
        resolvedServices.add(operation + ":" + type.getName() + suffix);
    }

    void commit() throws Exception {
        if (!staged) return;
        synchronized (services) {
            try {
                for (DeferredRegistration registration : pending) registration.commit();
                pending.clear();
            } catch (Exception failure) {
                try { owned.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
                throw failure;
            }
        }
    }

    private DeferredRegistration defer(RegistrationFactory factory) {
        DeferredRegistration registration = new DeferredRegistration(factory);
        pending.add(registration);
        owned.add(registration);
        return registration;
    }

    private <T> void validateStagedSingleton(Class<T> type, T service) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(service, "service");
        if (!type.isInstance(service)) throw new IllegalArgumentException(
                "service " + service.getClass().getName() + " is not an instance of " + type.getName());
        if (stagedSingletons.containsKey(type)) throw new IllegalStateException(
                "singleton already registered in activation: " + type.getName());
    }

    private void requireDescendantScope(ServiceScope lookupScope) {
        Objects.requireNonNull(lookupScope, "lookup scope");
        for (ServiceScope current = lookupScope; current != null; current = current.parent()) {
            if (current.equals(scope)) return;
        }
        throw new IllegalArgumentException("lookup scope must descend from " + scope.id());
    }

    CompositeRegistration ownedRegistrations() {
        return owned;
    }

    @Override
    public void close() throws Exception {
        owned.close();
    }

    @FunctionalInterface
    private interface RegistrationFactory {
        Registration create() throws Exception;
    }

    private static final class DeferredRegistration implements Registration {
        private final RegistrationFactory factory;
        private Registration delegate;
        private boolean closed;

        private DeferredRegistration(RegistrationFactory factory) { this.factory = factory; }

        private synchronized void commit() throws Exception {
            if (closed || delegate != null) return;
            delegate = factory.create();
        }

        @Override public synchronized void close() throws Exception {
            closed = true;
            if (delegate != null) {
                Registration current = delegate;
                delegate = null;
                current.close();
            }
        }
    }
}
