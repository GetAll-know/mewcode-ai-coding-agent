package com.codepilot.runtime.spi;

import com.codepilot.permission.PermissionChecker;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.plugin.builtin.CoreToolsPlugin;
import com.codepilot.runtime.plugin.builtin.PermissionPlugin;
import com.codepilot.tool.*;
import com.codepilot.tool.runtime.ToolExecutionStatus;
import com.codepilot.tool.runtime.ToolRuntime;
import com.codepilot.tool.runtime.adapter.PermissionPreInterceptor;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ContributionPointTest {
    @Test
    void promptContributorsAreOrderedTraceableAndRejectDuplicateIds() throws Exception {
        var scope = ServiceScope.global("prompt");
        PromptContributor late = contributor("late", 20, "third");
        PromptContributor early = contributor("early", 10, "second");
        var snapshot = PromptAggregator.aggregate("first", scope, List.of(late, early));
        assertEquals("first\n\nsecond\n\nthird", snapshot.text());
        assertEquals(List.of("base", "early", "late"), snapshot.contributorIds());
        assertThrows(IllegalStateException.class, () -> PromptAggregator.aggregate("", scope,
                List.of(early, contributor("early", 30, "duplicate"))));
    }

    @Test
    void testToolContributorExtendsRegistryWithoutUiOrAgentChangesAndConflictsFail() throws Exception {
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("tools");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        CodePilotPlugin contributor = toolPlugin("test-tools", "probe-a", tool("Probe"));
        try {
            manager.mountAll(List.of(contributor, new CoreToolsPlugin()));
            var factory = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow();
            try (var tools = factory.create(scope.child("agent-probe", ScopeType.AGENT))) {
                assertNotNull(tools.registry().get("Probe"));
            }
        } finally { manager.close(); }

        var conflictServices = new ServiceRegistry();
        var conflictScope = ServiceScope.global("tool-conflict");
        var conflictManager = new PluginManager(conflictServices, new RuntimeEventBus(), conflictScope);
        try {
            conflictManager.mountAll(List.of(
                    toolPlugin("test-one", "one", tool("Same")),
                    toolPlugin("test-two", "two", tool("Same")), new CoreToolsPlugin()));
            var factory = conflictServices.findSingleton(
                    conflictScope, AgentToolRegistryFactory.class).orElseThrow();
            assertThrows(IllegalStateException.class,
                    () -> factory.create(conflictScope.child("agent-conflict", ScopeType.AGENT)));
        } finally {
            conflictManager.close();
        }
    }

    @Test
    void pluginToolPermissionsCannotExceedDeclarationOrPolicyIntersection() throws Exception {
        var scope = ServiceScope.global("permission-intersection");
        var services = new ServiceRegistry();
        var policy = new PluginPermissionPolicy(
                Set.of(ToolCategory.READ, ToolCategory.COMMAND),
                Set.of(ToolCategory.READ, ToolCategory.COMMAND), Set.of(ToolCategory.READ));
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(
                    toolPlugin("command-plugin", "command-tools", tool("CommandTool", ToolCategory.COMMAND)),
                    new CoreToolsPlugin(),
                    new PermissionPlugin(Path.of("."), com.codepilot.permission.PermissionMode.DEFAULT, policy)));
            var factory = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow();
            var denied = assertThrows(SecurityException.class,
                    () -> factory.create(scope.child("agent-policy", ScopeType.AGENT)));
            assertTrue(denied.getMessage().contains("exceeds effective permission policy"));
        } finally {
            manager.close();
        }

        var undeclaredServices = new ServiceRegistry();
        var undeclaredScope = ServiceScope.global("undeclared-permission");
        var undeclaredManager = new PluginManager(undeclaredServices, new RuntimeEventBus(), undeclaredScope);
        CodePilotPlugin undeclared = new CodePilotPlugin() {
            public PluginDescriptor descriptor() { return PluginDescriptor.of("undeclared-plugin", "1.0.0"); }
            public Registration mount(PluginContext context) {
                return context.registerProvider(ToolContributor.class, "undeclared", new ToolContributor() {
                    public String id() { return "undeclared"; }
                    public Set<ToolCategory> requestedPermissions() { return Set.of(ToolCategory.READ); }
                    public List<? extends Tool> contribute(ServiceScope ignored) {
                        return List.of(tool("UnexpectedCommand", ToolCategory.COMMAND));
                    }
                });
            }
        };
        try {
            undeclaredManager.mountAll(List.of(undeclared, new CoreToolsPlugin()));
            var factory = undeclaredServices.findSingleton(
                    undeclaredScope, AgentToolRegistryFactory.class).orElseThrow();
            var denied = assertThrows(SecurityException.class,
                    () -> factory.create(undeclaredScope.child("agent-undeclared", ScopeType.AGENT)));
            assertTrue(denied.getMessage().contains("did not declare"));
        } finally {
            undeclaredManager.close();
        }
    }

    @Test
    void dynamicToolContributorAffectsOnlyNewToolSetsAndStillUsesPermissionIntersection()
            throws Exception {
        var scope = ServiceScope.global("dynamic-tools");
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var policy = new PluginPermissionPolicy(
                Set.of(ToolCategory.READ, ToolCategory.COMMAND),
                Set.of(ToolCategory.READ), Set.of(ToolCategory.READ));
        var staticManager = new PluginManager(services, events, scope);
        var core = new CoreToolsPlugin();
        var permission = new PermissionPlugin(Path.of("."),
                com.codepilot.permission.PermissionMode.DEFAULT, policy);
        staticManager.mountAll(List.of(core, permission));
        var dynamic = new DynamicPluginManager(services, events, scope);
        dynamic.adoptStatic(core);
        dynamic.adoptStatic(permission);
        var factory = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow();

        try (var before = factory.create(scope.child("agent-before", ScopeType.AGENT))) {
            assertTrue(before.registry().listTools().stream()
                    .noneMatch(tool -> tool.name().equals("DynamicRead")));

            dynamic.attach(toolPlugin("dynamic-read", "dynamic-read-tools",
                    tool("DynamicRead", ToolCategory.READ)), null);
            assertTrue(before.registry().listTools().stream()
                    .noneMatch(tool -> tool.name().equals("DynamicRead")));
            try (var after = factory.create(scope.child("agent-after", ScopeType.AGENT))) {
                assertNotNull(after.registry().get("DynamicRead"));
            }

            dynamic.attach(toolPlugin("dynamic-command", "dynamic-command-tools",
                    tool("DynamicCommand", ToolCategory.COMMAND)), null);
            SecurityException denied = assertThrows(SecurityException.class,
                    () -> factory.create(scope.child("agent-denied", ScopeType.AGENT)));
            assertTrue(denied.getMessage().contains("exceeds effective permission policy"));

            dynamic.detach("dynamic-command", DetachMode.CASCADE);
            dynamic.detach("dynamic-read", DetachMode.CASCADE);
            try (var afterDetach = factory.create(
                    scope.child("agent-after-detach", ScopeType.AGENT))) {
                assertTrue(afterDetach.registry().listTools().stream()
                        .noneMatch(tool -> tool.name().equals("DynamicRead")));
            }
        } finally {
            dynamic.close();
            staticManager.close();
        }
    }

    @Test
    void dynamicallyContributedToolStillPassesThroughExecutionPermissionCheck()
            throws Exception {
        var scope = ServiceScope.global("dynamic-tool-execution-permission");
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var staticManager = new PluginManager(services, events, scope);
        var core = new CoreToolsPlugin();
        var permission = new PermissionPlugin(Path.of("."),
                com.codepilot.permission.PermissionMode.DEFAULT,
                PluginPermissionPolicy.trustedDefaults());
        staticManager.mountAll(List.of(core, permission));
        var dynamic = new DynamicPluginManager(services, events, scope);
        dynamic.adoptStatic(core);
        dynamic.adoptStatic(permission);
        var calls = new AtomicInteger();
        Tool command = new Tool() {
            public String name() { return "DynamicGuardedCommand"; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.COMMAND; }
            public Map<String, Object> schema() {
                return Map.of("name", name(), "input_schema", Map.of());
            }
            public ToolResult execute(Map<String, Object> args) {
                calls.incrementAndGet();
                return ToolResult.success("unexpected");
            }
        };

        try {
            dynamic.attach(toolPlugin("dynamic-guarded-command", "dynamic-guarded-command-tools",
                    command), null);
            var factory = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow();
            var agentScope = scope.child("agent-runtime-permission", ScopeType.AGENT);
            try (var toolSet = factory.create(agentScope)) {
                assertNotNull(toolSet.registry().get("DynamicGuardedCommand"));
                var runtime = new ToolRuntime(toolSet.registry(),
                        toolSet.registry().globalScope(), null);
                var checker = services.findSingleton(scope, PermissionChecker.class).orElseThrow();
                runtime.addPreInterceptor(new PermissionPreInterceptor(checker));

                var result = runtime.execute("dynamic-call", null, "DynamicGuardedCommand",
                        Map.of(), "agent-runtime-permission", () -> false);

                assertEquals(ToolExecutionStatus.DENIED, result.status());
                assertTrue(result.output().contains("no interactive approval provider"));
                assertEquals(0, calls.get());
            }
        } finally {
            dynamic.close();
            staticManager.close();
        }
    }

    @Test
    void agentScopedDynamicToolIsVisibleOnlyToItsOwningAgent() throws Exception {
        var global = ServiceScope.global("dynamic-agent-tools-global");
        var profile = global.child("dynamic-agent-tools-profile", ScopeType.PROFILE);
        var agentA = profile.child("dynamic-agent-tools-a", ScopeType.AGENT);
        var agentB = profile.child("dynamic-agent-tools-b", ScopeType.AGENT);
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var staticManager = new PluginManager(services, events, profile);
        var core = new CoreToolsPlugin();
        var permission = new PermissionPlugin(Path.of("."),
                com.codepilot.permission.PermissionMode.DEFAULT);
        staticManager.mountAll(List.of(core, permission));
        var profileManager = new DynamicPluginManager(services, events, profile);
        profileManager.adoptStatic(core);
        profileManager.adoptStatic(permission);
        var agentManager = profileManager.createChild(agentA);
        var factory = services.findSingleton(profile, AgentToolRegistryFactory.class).orElseThrow();

        try {
            agentManager.attach(scopedToolPlugin("agent-a-tools", "agent-a-tools",
                    tool("AgentOnlyRead", ToolCategory.READ), ScopeType.AGENT), null);
            try (var toolsA = factory.create(agentA);
                 var toolsB = factory.create(agentB)) {
                assertNotNull(toolsA.registry().get("AgentOnlyRead"));
                assertNull(toolsB.registry().get("AgentOnlyRead"));
            }

            agentManager.close();
            try (var toolsAfterClose = factory.create(agentA)) {
                assertNull(toolsAfterClose.registry().get("AgentOnlyRead"));
            }
        } finally {
            profileManager.close();
            staticManager.close();
        }
    }

    private static PromptContributor contributor(String id, int order, String text) {
        return new PromptContributor() {
            public String id() { return id; }
            public int order() { return order; }
            public String contribute(ServiceScope scope) { return text; }
        };
    }
    private static CodePilotPlugin toolPlugin(String pluginId, String qualifier, Tool tool) {
        return scopedToolPlugin(pluginId, qualifier, tool, ScopeType.GLOBAL);
    }
    private static CodePilotPlugin scopedToolPlugin(String pluginId, String qualifier, Tool tool,
                                                  ScopeType scopeType) {
        return new CodePilotPlugin() {
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(pluginId, "1.0.0", Set.of(), Set.of(),
                        Set.of(scopeType), Void.class);
            }
            public CapabilityManifest capabilities() {
                return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                        new CapabilityManifest(Set.of(new CapabilityOffer(
                                new CapabilityKey(ToolContributor.class, qualifier),
                                "1.0.0", false)), Set.of()));
            }
            public Registration mount(PluginContext context) {
                return context.registerProvider(ToolContributor.class, qualifier, new ToolContributor() {
                    public String id() { return qualifier; }
                    public Set<ToolCategory> requestedPermissions() { return Set.of(tool.category()); }
                    public List<? extends Tool> contribute(ServiceScope scope) { return List.of(tool); }
                });
            }
        };
    }
    private static Tool tool(String name) {
        return tool(name, ToolCategory.READ);
    }
    private static Tool tool(String name, ToolCategory category) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return category; }
            public Map<String,Object> schema() { return Map.of("name",name,"input_schema",Map.of()); }
            public ToolResult execute(Map<String,Object> args) { return ToolResult.success("ok"); }
        };
    }
}
