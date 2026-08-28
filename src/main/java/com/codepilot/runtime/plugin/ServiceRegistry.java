package com.codepilot.runtime.plugin;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Hierarchical service registry with exact reversible registrations. */
public final class ServiceRegistry {
    private final Map<ServiceScope, Layer> layers = new LinkedHashMap<>();

    <T> Registration registerSingleton(ServiceScope scope, Class<T> type, T service) {
        validate(scope, type, service);
        synchronized (this) {
            Layer layer = layers.computeIfAbsent(scope, ignored -> new Layer());
            if (layer.singletons.containsKey(type)) {
                throw new IllegalStateException("singleton already registered in scope '"
                        + scope.id() + "': " + type.getName());
            }
            layer.singletons.put(type, service);
        }
        return Registration.once(() -> removeSingleton(scope, type, service));
    }

    <T> Registration registerProvider(
            ServiceScope scope, Class<T> type, String name, T provider) {
        validate(scope, type, provider);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("provider name is required");
        }
        synchronized (this) {
            Layer layer = layers.computeIfAbsent(scope, ignored -> new Layer());
            Map<String, Object> providers = layer.providers.computeIfAbsent(
                    type, ignored -> new LinkedHashMap<>());
            if (providers.containsKey(name)) {
                throw new IllegalStateException("provider already registered in scope '"
                        + scope.id() + "': " + type.getName() + "/" + name);
            }
            providers.put(name, provider);
        }
        return Registration.once(() -> removeProvider(scope, type, name, provider));
    }

    public synchronized <T> Optional<T> findSingleton(ServiceScope scope, Class<T> type) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            Layer layer = layers.get(current);
            if (layer == null) continue;
            Object value = layer.singletons.get(type);
            if (value != null) return Optional.of(type.cast(value));
        }
        return Optional.empty();
    }

    public synchronized <T> Optional<T> findProvider(
            ServiceScope scope, Class<T> type, String name) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            Layer layer = layers.get(current);
            if (layer == null) continue;
            Map<String, Object> providers = layer.providers.get(type);
            if (providers == null) continue;
            Object value = providers.get(name);
            if (value != null) return Optional.of(type.cast(value));
        }
        return Optional.empty();
    }

    /** Returns parent providers first and lets narrower scopes override by name. */
    public synchronized <T> Map<String, T> providers(ServiceScope scope, Class<T> type) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        LinkedHashMap<String, T> result = new LinkedHashMap<>();
        collectProviders(scope, type, result);
        return Map.copyOf(result);
    }

    public synchronized int layerCount() {
        return layers.size();
    }

    public synchronized boolean hasLayer(ServiceScope scope) {
        return layers.containsKey(scope);
    }

    private <T> void collectProviders(
            ServiceScope scope, Class<T> type, LinkedHashMap<String, T> target) {
        if (scope.parent() != null) collectProviders(scope.parent(), type, target);
        Layer layer = layers.get(scope);
        if (layer == null) return;
        Map<String, Object> values = layer.providers.get(type);
        if (values == null) return;
        values.forEach((name, value) -> target.put(name, type.cast(value)));
    }

    private synchronized void removeSingleton(ServiceScope scope, Class<?> type, Object service) {
        Layer layer = layers.get(scope);
        if (layer == null) return;
        layer.singletons.remove(type, service);
        prune(scope, layer);
    }

    private synchronized void removeProvider(
            ServiceScope scope, Class<?> type, String name, Object provider) {
        Layer layer = layers.get(scope);
        if (layer == null) return;
        Map<String, Object> providers = layer.providers.get(type);
        if (providers != null) {
            providers.remove(name, provider);
            if (providers.isEmpty()) layer.providers.remove(type);
        }
        prune(scope, layer);
    }

    private void prune(ServiceScope scope, Layer layer) {
        if (layer.singletons.isEmpty() && layer.providers.isEmpty()) {
            layers.remove(scope, layer);
        }
    }

    private static <T> void validate(ServiceScope scope, Class<T> type, T service) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(service, "service");
        if (!type.isInstance(service)) {
            throw new IllegalArgumentException("service " + service.getClass().getName()
                    + " is not an instance of " + type.getName());
        }
    }

    private static final class Layer {
        private final Map<Class<?>, Object> singletons = new LinkedHashMap<>();
        private final Map<Class<?>, Map<String, Object>> providers = new LinkedHashMap<>();
    }
}
