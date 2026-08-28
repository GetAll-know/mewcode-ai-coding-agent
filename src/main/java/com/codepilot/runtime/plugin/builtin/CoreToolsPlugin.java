package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.ToolContributor;
import com.codepilot.runtime.spi.AgentToolRegistryFactory;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolRegistry;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CoreToolsPlugin implements CodePilotPlugin {
    public PluginDescriptor descriptor() { return new PluginDescriptor("core-tools", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(AgentToolRegistryFactory.class), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) throws Exception {
        var factory = new ScopedFactory(context);
        context.registerSingleton(AgentToolRegistryFactory.class, factory);
        return Registration.noop();
    }

    private static final class ScopedFactory implements AgentToolRegistryFactory {
        private final PluginContext context;
        private final Map<String, List<? extends Tool>> dynamic = new java.util.LinkedHashMap<>();
        private final Set<ToolRegistry> active = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());

        private ScopedFactory(PluginContext context) {
            this.context = context;
        }

        @Override
        public synchronized ToolSet create(ServiceScope agentScope) throws Exception {
            if (agentScope == null || agentScope.type() != ScopeType.AGENT) {
                throw new IllegalArgumentException("Agent tool registry requires an Agent scope");
            }
            ToolRegistry registry = ToolRegistry.createDefault();
            var contributors = context.providersAt(agentScope, ToolContributor.class).values().stream()
                    .sorted(java.util.Comparator.comparingInt(ToolContributor::order)
                            .thenComparing(ToolContributor::id)).toList();
            var contributorIds = new java.util.HashSet<String>();
            for (ToolContributor contributor : contributors) {
                if (contributor.id() == null || contributor.id().isBlank()) {
                    throw new IllegalArgumentException("tool contributor id is required");
                }
                if (!contributorIds.add(contributor.id())) {
                    throw new IllegalStateException("duplicate tool contributor id: " + contributor.id());
                }
                var requested = contributor.requestedPermissions();
                if (requested == null) throw new IllegalArgumentException(
                        "tool contributor permissions are required: " + contributor.id());
                var policy = context.findSingletonAt(agentScope,
                                com.codepilot.runtime.spi.PluginPermissionPolicy.class)
                        .orElseGet(com.codepilot.runtime.spi.PluginPermissionPolicy::trustedDefaults);
                for (var tool : contributor.contribute(new ToolContributor.Context(agentScope, registry))) {
                    if (!requested.contains(tool.category())) throw new SecurityException(
                            "tool contributor '" + contributor.id() + "' did not declare " + tool.category());
                    if (!policy.allows(tool.category())) throw new SecurityException(
                            "tool contributor '" + contributor.id() + "' exceeds effective permission policy: "
                                    + tool.category());
                    registry.register(tool);
                }
            }
            dynamic.values().forEach(tools -> tools.forEach(tool -> registry.register(proxy(tool))));
            active.add(registry);
            return new ToolSet(registry, Registration.once(() -> remove(registry)));
        }

        @Override
        public synchronized Registration publishDynamic(String sourceId, List<? extends Tool> tools) {
            if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("tool source id is required");
            List<? extends Tool> copy = tools == null ? List.of() : List.copyOf(tools);
            if (dynamic.putIfAbsent(sourceId, copy) != null) {
                throw new IllegalStateException("dynamic tool source already published: " + sourceId);
            }
            var registrations = new java.util.IdentityHashMap<ToolRegistry, java.util.List<Registration>>();
            try {
                for (ToolRegistry registry : active) {
                    var owned = new java.util.ArrayList<Registration>();
                    registrations.put(registry, owned);
                    for (Tool tool : copy) owned.add(registry.register(proxy(tool)));
                }
            } catch (RuntimeException failure) {
                registrations.values().forEach(ScopedFactory::closeQuietly);
                dynamic.remove(sourceId);
                throw failure;
            }
            return Registration.once(() -> {
                synchronized (ScopedFactory.this) {
                    dynamic.remove(sourceId, copy);
                    for (var owned : registrations.values()) closeAll(owned);
                }
            });
        }

        private synchronized void remove(ToolRegistry registry) {
            active.remove(registry);
        }

        private static Tool proxy(Tool delegate) {
            return new Tool() {
                public String name() { return delegate.name(); }
                public String description() { return delegate.description(); }
                public com.codepilot.tool.ToolCategory category() { return delegate.category(); }
                public java.util.Map<String, Object> schema() { return delegate.schema(); }
                public com.codepilot.tool.ToolResult execute(java.util.Map<String, Object> args) {
                    return delegate.execute(args);
                }
                public boolean shouldDefer() { return delegate.shouldDefer(); }
            };
        }

        private static void closeQuietly(List<Registration> registrations) {
            try { closeAll(registrations); } catch (Exception ignored) { }
        }

        private static void closeAll(List<Registration> registrations) throws Exception {
            Exception failure = null;
            for (int index = registrations.size() - 1; index >= 0; index--) {
                try { registrations.get(index).close(); }
                catch (Exception closeFailure) {
                    if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) throw failure;
        }
    }
}
