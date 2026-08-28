package com.codepilot.tool;

import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceScope;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Scope-aware tool definitions, restrictions and per-scope deferred discovery. */
public class ToolRegistry {
    public static final int MAX_OUTPUT_CHARS = 10_000;

    private final ServiceScope globalScope = ServiceScope.global("tools-global");
    private final Map<ServiceScope, Layer> layers = new LinkedHashMap<>();

    public ServiceScope globalScope() { return globalScope; }

    public ServiceScope createScope(String id, ScopeType type, ServiceScope parent) {
        return (parent == null ? globalScope : parent).child(id, type);
    }

    public Registration register(Tool tool) { return register(globalScope, tool); }

    public synchronized Registration register(ServiceScope scope, Tool tool) {
        if (scope == null) throw new IllegalArgumentException("tool scope is required");
        if (tool == null) throw new IllegalArgumentException("tool is required");
        Layer layer = layers.computeIfAbsent(scope, ignored -> new Layer());
        if (layer.tools.containsKey(tool.name())) {
            throw new IllegalStateException("tool already registered in scope '"
                    + scope.id() + "': " + tool.name());
        }
        layer.tools.put(tool.name(), tool);
        return Registration.once(() -> remove(scope, tool));
    }

    public synchronized Registration restrict(ServiceScope scope, Set<String> allow, Set<String> deny) {
        Layer layer = layers.computeIfAbsent(scope, ignored -> new Layer());
        Restriction restriction = new Restriction(allow, deny);
        layer.restrictions.add(restriction);
        return Registration.once(() -> {
            synchronized (ToolRegistry.this) {
                Layer current = layers.get(scope);
                if (current == null) return;
                current.restrictions.remove(restriction);
                prune(scope, current);
            }
        });
    }

    public synchronized void releaseScope(ServiceScope scope) {
        if (scope == null || scope.equals(globalScope)) return;
        layers.remove(scope);
    }

    public synchronized boolean hasLayer(ServiceScope scope) { return layers.containsKey(scope); }
    public synchronized long activeChildLayerCount() {
        return layers.keySet().stream().filter(scope -> !scope.equals(globalScope)).count();
    }

    public Tool get(String name) { return get(globalScope, name); }

    public synchronized Tool get(ServiceScope scope, String name) {
        if (!isAllowed(scope, name)) return null;
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            Layer layer = layers.get(current);
            if (layer != null && layer.tools.containsKey(name)) return layer.tools.get(name);
        }
        return null;
    }

    public List<Tool> listTools() { return listTools(globalScope); }

    public synchronized List<Tool> listTools(ServiceScope scope) {
        LinkedHashMap<String, Tool> resolved = new LinkedHashMap<>();
        collectDefinitions(scope, resolved);
        resolved.entrySet().removeIf(entry -> !isAllowed(scope, entry.getKey()));
        return List.copyOf(resolved.values());
    }

    public void markDiscovered(String name) { markDiscovered(globalScope, name); }

    public synchronized void markDiscovered(ServiceScope scope, String name) {
        if (get(scope, name) != null) {
            layers.computeIfAbsent(scope, ignored -> new Layer()).discovered.add(name);
        }
    }

    public boolean isDiscovered(String name) { return isDiscovered(globalScope, name); }

    public synchronized boolean isDiscovered(ServiceScope scope, String name) {
        Layer layer = layers.get(scope);
        return layer != null && layer.discovered.contains(name);
    }

    public List<String> getDeferredToolNames() { return getDeferredToolNames(globalScope); }

    public synchronized List<String> getDeferredToolNames(ServiceScope scope) {
        return listTools(scope).stream().filter(Tool::shouldDefer)
                .filter(tool -> !isDiscovered(scope, tool.name())).map(Tool::name).toList();
    }

    public List<Map<String, Object>> getAllSchemas(String protocol) {
        return getAllSchemas(protocol, globalScope);
    }

    public synchronized List<Map<String, Object>> getAllSchemas(String protocol, ServiceScope scope) {
        var schemas = new ArrayList<Map<String, Object>>();
        for (Tool tool : listTools(scope)) {
            if (tool.shouldDefer() && !isDiscovered(scope, tool.name())) continue;
            schemas.add(schema(tool, protocol));
        }
        return List.copyOf(schemas);
    }

    public List<Tool> getDeferredTools() { return getDeferredTools(globalScope); }

    public synchronized List<Tool> getDeferredTools(ServiceScope scope) {
        return listTools(scope).stream().filter(Tool::shouldDefer).toList();
    }

    public List<Map<String, Object>> searchDeferred(String query, int maxResults, String protocol) {
        return searchDeferred(globalScope, query, maxResults, protocol);
    }

    public synchronized List<Map<String, Object>> searchDeferred(
            ServiceScope scope, String query, int maxResults, String protocol) {
        String lower = query.toLowerCase();
        var matches = new ArrayList<Map<String, Object>>();
        for (Tool tool : getDeferredTools(scope)) {
            if (tool.name().toLowerCase().contains(lower)
                    || tool.description().toLowerCase().contains(lower)) {
                matches.add(schema(tool, protocol));
                if (matches.size() >= maxResults) break;
            }
        }
        return List.copyOf(matches);
    }

    public List<Map<String, Object>> findDeferredByNames(List<String> names, String protocol) {
        return findDeferredByNames(globalScope, names, protocol);
    }

    public synchronized List<Map<String, Object>> findDeferredByNames(
            ServiceScope scope, List<String> names, String protocol) {
        Set<String> wanted = new HashSet<>();
        names.forEach(name -> wanted.add(name.toLowerCase()));
        return getDeferredTools(scope).stream()
                .filter(tool -> wanted.contains(tool.name().toLowerCase()))
                .map(tool -> schema(tool, protocol)).toList();
    }

    private boolean isAllowed(ServiceScope scope, String name) {
        List<ServiceScope> chain = new ArrayList<>();
        for (ServiceScope current = scope; current != null; current = current.parent()) chain.add(current);
        for (int index = chain.size() - 1; index >= 0; index--) {
            Layer layer = layers.get(chain.get(index));
            if (layer == null) continue;
            for (Restriction restriction : layer.restrictions) {
                if (!restriction.allows(name)) return false;
            }
        }
        return true;
    }

    private void collectDefinitions(ServiceScope scope, LinkedHashMap<String, Tool> target) {
        if (scope.parent() != null) collectDefinitions(scope.parent(), target);
        Layer layer = layers.get(scope);
        if (layer != null) target.putAll(layer.tools);
    }

    private synchronized void remove(ServiceScope scope, Tool tool) {
        Layer layer = layers.get(scope);
        if (layer == null) return;
        layer.tools.remove(tool.name(), tool);
        layer.discovered.remove(tool.name());
        prune(scope, layer);
    }

    private void prune(ServiceScope scope, Layer layer) {
        if (layer.tools.isEmpty() && layer.restrictions.isEmpty() && layer.discovered.isEmpty()) {
            layers.remove(scope, layer);
        }
    }

    private static Map<String, Object> schema(Tool tool, String protocol) {
        Map<String, Object> base = tool.schema();
        if ("openai".equals(protocol)) {
            Object rawName = base.get("name");
            String name = rawName instanceof String value && !value.isBlank()
                    ? value : tool.name();
            Object rawDescription = base.get("description");
            String description = rawDescription instanceof String value
                    ? value : tool.description();
            Object parameters = base.getOrDefault("input_schema", Map.of());
            return Map.of("type", "function", "name", name,
                    "description", description == null ? "" : description,
                    "parameters", parameters == null ? Map.of() : parameters);
        }
        return base;
    }

    public static ToolRegistry createDefault() {
        var registry = new ToolRegistry();
        registry.register(new com.codepilot.tool.impl.ReadFileTool());
        registry.register(new com.codepilot.tool.impl.WriteFileTool());
        registry.register(new com.codepilot.tool.impl.EditFileTool());
        registry.register(new com.codepilot.tool.impl.BashTool());
        registry.register(new com.codepilot.tool.impl.GlobTool());
        registry.register(new com.codepilot.tool.impl.GrepTool());
        return registry;
    }

    private record Restriction(Set<String> allow, Set<String> deny) {
        private Restriction {
            allow = allow == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(allow));
            deny = deny == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(deny));
        }

        private boolean allows(String name) {
            return !deny.contains(name) && (allow.isEmpty() || allow.contains(name));
        }
    }

    private static final class Layer {
        private final Map<String, Tool> tools = new LinkedHashMap<>();
        private final List<Restriction> restrictions = new ArrayList<>();
        private final Set<String> discovered = new LinkedHashSet<>();
    }
}
