package com.mewcode.runtime;

import com.mewcode.config.ProviderConfig;
import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.runtime.plugin.ScopeType;
import com.mewcode.runtime.plugin.CapabilityKey;
import com.mewcode.runtime.plugin.CapabilityManifest;
import com.mewcode.runtime.plugin.CapabilityOffer;
import com.mewcode.runtime.plugin.CapabilityRequirement;
import com.mewcode.runtime.plugin.DetachMode;
import com.mewcode.runtime.plugin.DynamicPluginManager;
import com.mewcode.runtime.plugin.DynamicPluginState;
import com.mewcode.runtime.plugin.MewCodePlugin;
import com.mewcode.runtime.plugin.PluginContext;
import com.mewcode.runtime.plugin.PluginDescriptor;
import com.mewcode.runtime.plugin.Registration;
import com.mewcode.session.event.SessionHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileRuntimeScopeIntegrationTest {
    @TempDir Path temp;

    private static final CapabilityKey DYNAMIC_GREETING =
            CapabilityKey.of(DynamicGreeting.class);

    @Test
    void productionBootstrapMountsProfileServicesBetweenGlobalAndAgentScopes()
            throws Exception {
        var provider = new ProviderConfig();
        provider.setName("local-contract");
        provider.setProtocol("openai-compat");
        provider.setModel("contract-model");
        provider.setApiKey("test-placeholder");
        provider.setBaseUrl("http://127.0.0.1:9");
        var request = new RuntimeBootstrap.ProfileRequest(temp, "session-a", provider, "",
                List.of(), List.of(), new com.mewcode.teams.TeamManager(), ignored -> { },
                SkillEvolutionConfig.defaults(), Map.of(), "test", null, "profile-a");

        try (var runtime = RuntimeBootstrap.startProfile(request)) {
            var profile = (ProfileRuntime) runtime;
            assertEquals(ScopeType.GLOBAL, runtime.globalScope().type());
            assertEquals(ScopeType.PROFILE, profile.scope().type());
            assertEquals(runtime.globalScope(), profile.scope().parent());
            assertTrue(runtime.pluginDescriptors().values().stream()
                    .allMatch(descriptor -> descriptor.requires().isEmpty()
                            && descriptor.optional().isEmpty()));
            var recorder = runtime.openSession("session-a", false);
            recorder.sessionStarted(new SessionHeader(1, temp.toString(), 1,
                    "", null, false, "profile-a"));
            var agent = runtime.createAgent("session-a");
            assertNotNull(agent);
            assertEquals("session-a", agent.getSessionId());
            assertEquals("session-a", agent.getAgentId());
            agent.recordSkillInvocation(new com.mewcode.skill.SkillHost.Invocation(
                    "inspect", "a".repeat(64), "inline", "test", List.of()), "body");
            var correlated = recorder.log().events().getLast();
            assertEquals("profile-a", correlated.data().path("profile_id").asText());
            assertEquals("session-a", correlated.data().path("agent_id").asText());
            assertEquals("session-a", correlated.data().path("session_id").asText());
            assertEquals("session-a", correlated.data().path("trace_id").asText());
            var agentPlugins = profile.agentDynamicPlugins(agent);
            try (var lease = agentPlugins
                    .<com.mewcode.runtime.spi.AgentToolRegistryFactory>ref(CapabilityKey.of(
                            com.mewcode.runtime.spi.AgentToolRegistryFactory.class)).acquire()) {
                assertNotNull(lease.service());
            }
            recorder.userMessage("ordinary session");
            recorder.sessionEnded("completed");
            agent.close();
            var closedFailure = assertThrows(IllegalStateException.class,
                    () -> agentPlugins.attach(profilePlugin("after-agent-close",
                            context -> Registration.noop()), null));
            assertTrue(closedFailure.getMessage().contains("closed"));
        }
        Path evolution = temp.resolve(".mewcode/skill-evolution/profiles/profile-a");
        assertFalse(java.nio.file.Files.exists(evolution.resolve("distillation-jobs.jsonl")));
        assertFalse(java.nio.file.Files.exists(evolution.resolve("candidates/candidates.jsonl")));
        assertFalse(java.nio.file.Files.exists(evolution.resolve("skills")));
    }

    @Test
    void optionalPluginCanBeDisabledAndRequiredPluginFailureIsExplicit() throws Exception {
        var optionalDisabled = request("optional", Map.of("disabled", List.of("telemetry")));
        try (var runtime = RuntimeBootstrap.startProfile(optionalDisabled)) {
            assertFalse(runtime.pluginStatuses().containsKey("telemetry"));
        }

        var requiredDisabled = request("required", Map.of("disabled", List.of("core-tools")));
        com.mewcode.runtime.plugin.PluginLoadException failure = assertThrows(
                com.mewcode.runtime.plugin.PluginLoadException.class,
                () -> RuntimeBootstrap.startProfile(requiredDisabled));
        assertTrue(failure.getMessage().contains("missing required capability"));
        assertTrue(failure.getMessage().contains("AgentToolRegistryFactory"));
    }

    @Test
    void productionProfileRequiresExplicitDynamicEnablement() throws Exception {
        try (var runtime = RuntimeBootstrap.startProfile(request("dynamic-disabled", Map.of()))) {
            MewCodePlugin greeting = profilePlugin("disabled-greeting", context ->
                    context.registerSingleton(DynamicGreeting.class, () -> "hello"));
            assertThrows(IllegalStateException.class,
                    () -> runtime.dynamicPlugins().attach(greeting, null));
            assertTrue(runtime.pluginViews().stream()
                    .allMatch(view -> view.source().equals("STATIC_RUNTIME")));
        }
    }

    @Test
    void legacyRuntimeFileWithoutPluginSettingsStartsInStaticCompatibleMode() throws Exception {
        Path workDir = temp.resolve("legacy-runtime-file");
        Files.createDirectories(workDir.resolve(".mewcode"));
        Files.writeString(workDir.resolve(".mewcode/runtime.yaml"), """
                skillEvolution:
                  enabled: false
                memory:
                  enabled: true
                  autoCapture: false
                """);
        var provider = provider("legacy-runtime-file");
        var request = new ProfileRuntimeLauncher.Request(workDir, "legacy-session", provider,
                "", List.of(), List.of(), new com.mewcode.teams.TeamManager(), ignored -> { });

        try (var runtime = RuntimeBootstrap.startProfile(request)) {
            assertTrue(runtime.config().plugins().isEmpty());
            assertTrue(runtime.pluginStatuses().containsKey("agent-runtime"));
            var recorder = runtime.openSession("legacy-session", false);
            recorder.userMessage("legacy configuration remains usable");
            recorder.flush();
            assertEquals("legacy configuration remains usable",
                    recorder.log().events().getLast().data().path("content").asText());
            assertThrows(IllegalStateException.class, () -> runtime.dynamicPlugins().attach(
                    profilePlugin("legacy-dynamic-write", context -> Registration.noop()), null));
        }
    }

    @Test
    void omittedAndExplicitlyDisabledDynamicSettingsProduceTheSameStaticComposition()
            throws Exception {
        var omittedRequest = requestAt(temp.resolve("dynamic-omitted"),
                "static-parity", Map.of());
        var disabledRequest = requestAt(temp.resolve("dynamic-explicitly-disabled"),
                "static-parity", Map.of("dynamicEnabled", false));

        List<String> omittedComposition;
        try (var omitted = RuntimeBootstrap.startProfile(omittedRequest)) {
            omittedComposition = staticComposition(omitted);
            assertThrows(IllegalStateException.class, () -> omitted.dynamicPlugins().attach(
                    profilePlugin("omitted-write", context -> Registration.noop()), null));
        }
        try (var disabled = RuntimeBootstrap.startProfile(disabledRequest)) {
            assertEquals(omittedComposition, staticComposition(disabled));
            assertThrows(IllegalStateException.class, () -> disabled.dynamicPlugins().attach(
                    profilePlugin("disabled-write", context -> Registration.noop()), null));
        }
    }

    @Test
    void productionProfileSupportsRuntimeCapabilityAttachAndDetach() throws Exception {
        ProfileApplicationRuntime runtime = RuntimeBootstrap.startProfile(request(
                "dynamic", Map.of("dynamicEnabled", true)));
        DynamicPluginManager dynamic = (DynamicPluginManager) runtime.dynamicPlugins();
        MewCodePlugin greeting = profilePlugin("dynamic-greeting", context ->
                context.registerSingleton(DynamicGreeting.class, () -> "hello"));

        try (runtime) {
            assertTrue(runtime.pluginViews().stream()
                    .filter(item -> item.source().equals("STATIC_RUNTIME"))
                    .allMatch(item -> item.failureReason().isBlank()));
            assertEquals(DynamicPluginState.ACTIVE, dynamic.attach(greeting, null).state());
            try (var lease = dynamic.<DynamicGreeting>ref(DYNAMIC_GREETING).acquire()) {
                assertEquals("hello", lease.service().message());
                var view = runtime.pluginViews().stream()
                        .filter(item -> item.id().equals("dynamic-greeting")).findFirst().orElseThrow();
                assertEquals("HOST_INSTANCE", view.source());
                assertEquals(1, view.inFlight());
                assertTrue(view.offers().contains(
                        DynamicGreeting.class.getName() + "@1.0.0"));
            }

            CapabilityKey missing = new CapabilityKey(Runnable.class, "missing");
            MewCodePlugin waiting = profilePlugin("waiting-consumer", new CapabilityManifest(
                    Set.of(), Set.of(CapabilityRequirement.required(missing))),
                    context -> Registration.noop());
            assertEquals(DynamicPluginState.WAITING, dynamic.attach(waiting, null).state());
            var waitingView = runtime.pluginViews().stream()
                    .filter(item -> item.id().equals("waiting-consumer")).findFirst().orElseThrow();
            assertEquals("WAITING", waitingView.state());
            assertTrue(waitingView.failureReason().startsWith("missing-capability:"));
            assertEquals(List.of("java.lang.Runnable/missing[REQUIRED]"),
                    waitingView.capabilityRequirements());
            assertEquals(List.of("java.lang.Runnable/missing=MISSING"), waitingView.bindings());

            assertEquals(DynamicPluginState.REMOVED,
                    dynamic.detach("dynamic-greeting", DetachMode.REJECT_IF_REQUIRED).state());
            assertThrows(IllegalStateException.class,
                    () -> dynamic.<DynamicGreeting>ref(DYNAMIC_GREETING).acquire());
        }
        assertThrows(IllegalStateException.class, () -> dynamic.attach(greeting, null));
    }

    private RuntimeBootstrap.ProfileRequest request(String session, Map<String, Object> plugins) {
        return requestAt(temp, session, plugins);
    }

    private RuntimeBootstrap.ProfileRequest requestAt(
            Path workDir, String session, Map<String, Object> plugins) {
        return new RuntimeBootstrap.ProfileRequest(workDir, session, provider(session), "", List.of(),
                List.of(), new com.mewcode.teams.TeamManager(), ignored -> { },
                SkillEvolutionConfig.defaults(), plugins, "test", null, "profile-" + session);
    }

    private static ProviderConfig provider(String name) {
        var provider = new ProviderConfig();
        provider.setName("local-" + name);
        provider.setProtocol("openai-compat");
        provider.setModel("contract-model");
        provider.setApiKey("test-placeholder");
        provider.setBaseUrl("http://127.0.0.1:9");
        return provider;
    }

    private static List<String> staticComposition(ProfileApplicationRuntime runtime) {
        return runtime.pluginViews().stream()
                .map(view -> view.id() + "|" + view.state() + "|" + view.source()
                        + "|" + view.offers() + "|"
                        + view.capabilityRequirements() + "|" + view.bindings())
                .sorted().toList();
    }

    private static MewCodePlugin profilePlugin(String id, PluginMount mount) {
        return profilePlugin(id, new CapabilityManifest(
                Set.of(new CapabilityOffer(DYNAMIC_GREETING, "1.0.0", true)), Set.of()), mount);
    }

    private static MewCodePlugin profilePlugin(String id, CapabilityManifest manifest,
                                               PluginMount mount) {
        return new MewCodePlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1.0.0", Set.of(), Set.of(),
                        Set.of(ScopeType.PROFILE), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                return manifest;
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                return mount.mount(context);
            }
        };
    }

    private interface DynamicGreeting {
        String message();
    }

    @FunctionalInterface
    private interface PluginMount {
        Registration mount(PluginContext context) throws Exception;
    }
}
