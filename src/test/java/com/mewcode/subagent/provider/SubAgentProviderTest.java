package com.mewcode.subagent.provider;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;
import com.mewcode.subagent.AgentTool;
import com.mewcode.subagent.SubAgentSpec;
import com.mewcode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

class SubAgentProviderTest {
    @TempDir Path project;
    @Test
    void unsupportedModeCapabilityDepthAndPreCancelledStartFailLoudly() {
        SubAgentProvider provider = provider(Set.of(SubAgentMode.SYNC), Set.of(), 1);
        assertThrows(SubAgentCapabilityException.class, () -> provider.validate(
                request(SubAgentMode.BACKGROUND, "", 1, false, () -> false)));
        assertThrows(SubAgentCapabilityException.class, () -> provider.validate(
                request(SubAgentMode.SYNC, "worktree", 1, false, () -> false)));
        assertThrows(SubAgentCapabilityException.class, () -> provider.validate(
                request(SubAgentMode.SYNC, "", 2, false, () -> false)));
        assertThrows(SubAgentCapabilityException.class, () -> provider.validate(
                request(SubAgentMode.SYNC, "", 1, false, () -> true)));
    }

    @Test
    void agentToolRoutesSyncExecutionThroughUnifiedProvider() {
        LlmClient unused = (conversation, tools) -> { throw new AssertionError("legacy path called"); };
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        var tool = new AgentTool(unused, new ToolRegistry(), "openai", config);
        var captured = new AtomicReference<SubAgentStartRequest>();
        tool.setSubAgentProvider(new SubAgentProvider() {
            public SubAgentProviderDescriptor descriptor() {
                return new SubAgentProviderDescriptor("fake", EnumSet.of(SubAgentMode.SYNC),
                        EnumSet.of(SubAgentCapability.PERSONA, SubAgentCapability.TOOL_FILTERING), 1);
            }
            public SubAgentResult start(SubAgentStartRequest request) {
                captured.set(request);
                return SubAgentResult.success("routed");
            }
        });

        var result = tool.execute(Map.of("description", "test task", "prompt", "do work",
                "subagent_type", "general-purpose"));

        assertFalse(result.isError());
        assertEquals("routed", result.output());
        assertEquals(SubAgentMode.SYNC, captured.get().mode());
    }

    @Test
    void skillForkUsesProviderAndCarriesAllowedToolsAndContext() {
        LlmClient unused = (conversation, tools) -> { throw new AssertionError(); };
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        var tool = new AgentTool(unused, new ToolRegistry(), "openai", config);
        var captured = new AtomicReference<SubAgentStartRequest>();
        tool.setSubAgentProvider(new SubAgentProvider() {
            public SubAgentProviderDescriptor descriptor() {
                return new SubAgentProviderDescriptor("fake", Set.of(SubAgentMode.FORK),
                        Set.of(SubAgentCapability.TOOL_FILTERING), 1);
            }
            public SubAgentResult start(SubAgentStartRequest request) {
                captured.set(request);
                return SubAgentResult.success("launched");
            }
        });

        String output = tool.executeSkillFork("review", "body",
                List.of(new com.mewcode.conversation.Message("user", "context")),
                List.of("ReadFile"), "model");

        assertEquals("launched", output);
        assertEquals(SubAgentMode.FORK, captured.get().mode());
        assertEquals(List.of("ReadFile"), captured.get().spec().tools());
        assertTrue(captured.get().prompt().contains("context"));
    }

    @Test
    void synchronousAgentToolPassesTightenedParentPermissionsToChild() {
        AtomicInteger turns = new AtomicInteger();
        AtomicInteger commandCalls = new AtomicInteger();
        LlmClient client = (conversation, schemas) -> {
            var events = new LinkedBlockingQueue<com.mewcode.llm.StreamEvent>();
            if (turns.getAndIncrement() == 0) {
                events.add(new com.mewcode.llm.StreamEvent.ToolCallStart(
                        "command", "CommandProbe"));
                events.add(new com.mewcode.llm.StreamEvent.ToolCallComplete(
                        "command", "CommandProbe", Map.of()));
                events.add(new com.mewcode.llm.StreamEvent.StreamEnd("tool_use", 2, 1));
            } else {
                events.add(new com.mewcode.llm.StreamEvent.TextDelta("done"));
                events.add(new com.mewcode.llm.StreamEvent.StreamEnd("end_turn", 2, 1));
            }
            return events;
        };
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.mewcode.tool.Tool() {
            public String name() { return "CommandProbe"; }
            public String description() { return "test"; }
            public com.mewcode.tool.ToolCategory category() {
                return com.mewcode.tool.ToolCategory.COMMAND;
            }
            public Map<String, Object> schema() {
                return Map.of("name", name(), "input_schema", Map.of());
            }
            public com.mewcode.tool.ToolResult execute(Map<String, Object> args) {
                commandCalls.incrementAndGet();
                return com.mewcode.tool.ToolResult.success("unexpected");
            }
        });
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        var tool = new AgentTool(client, registry, "openai", config);
        tool.setPermissionChecker(new com.mewcode.permission.PermissionChecker(
                com.mewcode.permission.PermissionMode.DEFAULT, project));

        var result = tool.execute(Map.of("description", "permission test",
                "prompt", "run command", "subagent_type", "general-purpose"));

        assertFalse(result.isError());
        assertEquals(0, commandCalls.get());
    }

    private static SubAgentProvider provider(Set<SubAgentMode> modes,
                                             Set<SubAgentCapability> capabilities, int depth) {
        return new SubAgentProvider() {
            public SubAgentProviderDescriptor descriptor() {
                return new SubAgentProviderDescriptor("test", modes, capabilities, depth);
            }
            public SubAgentResult start(SubAgentStartRequest request) { return SubAgentResult.success("ok"); }
        };
    }

    private static SubAgentStartRequest request(SubAgentMode mode, String isolation, int depth,
                                                boolean structured,
                                                com.mewcode.tool.runtime.CancellationToken token) {
        return new SubAgentStartRequest(mode, SubAgentSpec.GENERAL_PURPOSE,
                "task", "prompt", "", isolation, "", depth, structured, "", token);
    }
}
