package com.codepilot.runtime.plugin.builtin;

import com.codepilot.agent.Agent;
import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.AgentFactory;
import com.codepilot.runtime.spi.AgentToolRegistryFactory;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.tool.ToolRegistry;

import java.util.Set;

public final class AgentRuntimePlugin implements CodePilotPlugin {
    private final ProviderConfig provider;
    private final java.nio.file.Path workDir;
    public AgentRuntimePlugin(ProviderConfig provider) { this(provider, java.nio.file.Path.of(System.getProperty("user.dir"))); }
    public AgentRuntimePlugin(ProviderConfig provider, java.nio.file.Path workDir) {
        this.provider = provider;
        this.workDir = workDir.toAbsolutePath().normalize();
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("agent-runtime", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(AgentFactory.class), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(LlmClient.class)),
                        CapabilityRequirement.required(CapabilityKey.of(AgentToolRegistryFactory.class)),
                        CapabilityRequirement.required(CapabilityKey.of(PermissionChecker.class)),
                        CapabilityRequirement.required(CapabilityKey.of(com.codepilot.hook.HookEngine.class)),
                        CapabilityRequirement.required(CapabilityKey.of(SessionFactory.class)))));
    }
    public Registration mount(PluginContext context) {
        AgentFactory factory = request -> {
            LlmClient client = context.findSingleton(LlmClient.class).orElseThrow(() -> new IllegalStateException("LLM service missing"));
            AgentToolRegistryFactory toolFactory = context.findSingleton(AgentToolRegistryFactory.class)
                    .orElseThrow(() -> new IllegalStateException("Agent tool registry factory missing"));
            PermissionChecker permissions = context.findSingleton(PermissionChecker.class).orElseThrow(() -> new IllegalStateException("permission service missing"));
            com.codepilot.hook.HookEngine hooks = context.findSingleton(com.codepilot.hook.HookEngine.class)
                    .orElseThrow(() -> new IllegalStateException("hook service missing"));
            SessionFactory sessions = context.findSingleton(SessionFactory.class)
                    .orElseThrow(() -> new IllegalStateException("session factory missing"));
            var recorder = sessions.current(request.sessionId()).orElseThrow(() ->
                    new IllegalStateException("session is not open: " + request.sessionId()));
            String agentId = scopeId(request.agentScope(), ScopeType.AGENT, "agent-");
            String profileId = scopeId(request.agentScope(), ScopeType.PROFILE, "profile-");
            var toolSet = toolFactory.create(request.agentScope());
            try {
                Agent agent = new Agent(client, toolSet.registry(), provider.getProtocol(), provider);
                agent.setOwnedToolSet(toolSet.closeRegistration());
                agent.setChecker(permissions);
                agent.setHookEngine(hooks);
                agent.setSessionId(request.sessionId());
                agent.setAgentId(agentId);
                agent.setSessionRecorder(new com.codepilot.session.event.SessionEventRecorder(
                        recorder.log(), profileId, agentId));
                agent.setWorkDir(workDir.toString());
                String projectId = context.findSingleton(com.codepilot.memory.v2.MemoryRuntimeIdentity.class)
                        .map(com.codepilot.memory.v2.MemoryRuntimeIdentity::projectId)
                        .orElseGet(() -> projectId(workDir));
                agent.setTurnContextRuntime(request.agentScope(), profileId, projectId,
                        context.providers(com.codepilot.runtime.spi.TurnContextContributor.class).values(),
                        context.findSingleton(com.codepilot.memory.v2.api.WorkingMemoryReader.class)
                                .orElse(com.codepilot.memory.v2.api.WorkingMemoryReader.empty()));
                return agent;
            } catch (RuntimeException | Error failure) {
                try { toolSet.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
                throw failure;
            }
        };
        context.registerSingleton(AgentFactory.class, factory);
        return Registration.noop();
    }

    private static String projectId(java.nio.file.Path path) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(path.toRealPath().toString().toLowerCase(java.util.Locale.ROOT)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "project-" + java.util.HexFormat.of().formatHex(digest);
        } catch (Exception failure) {
            return "";
        }
    }

    private static String scopeId(ServiceScope scope, ScopeType type, String prefix) {
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            if (current.type() == type) return current.id().startsWith(prefix)
                    ? current.id().substring(prefix.length()) : current.id();
        }
        return "";
    }
}
