package com.mewcode.runtime;

import com.mewcode.evolution.EvolutionStatusService;
import com.mewcode.evolution.install.SkillInstallationPlugin;
import com.mewcode.evolution.review.SkillReviewService;
import com.mewcode.llm.LlmClient;
import com.mewcode.permission.PermissionChecker;
import com.mewcode.runtime.plugin.*;
import com.mewcode.runtime.plugin.builtin.ApplicationToolsPlugin;
import com.mewcode.runtime.spi.*;

import java.util.Map;

/** Profile-scoped extension of the stable application facade. */
public interface ProfileApplicationRuntime extends ApplicationRuntime {
    RuntimeEventBus events();
    DynamicPluginRuntime dynamicPlugins();
    com.mewcode.memory.v2.api.MemoryService memoryV2();
    LlmClient llm();
    LlmClientFactory llmFactory();
    PermissionChecker permissions();
    com.mewcode.hook.HookEngine hooks();
    SkillExecutionService skillExecution();
    McpConnector mcp();
    ApplicationToolsPlugin.Services applicationTools();
    com.mewcode.session.event.SessionEventRecorder openSession(String sessionId,
                                                               boolean recover) throws Exception;
    void closeSession(String sessionId) throws Exception;
    com.mewcode.agent.Agent createAgent(String sessionId) throws Exception;
    EvolutionStatusService evolutionStatus();
    SkillReviewService review();
    SkillInstallationPlugin installer();
    com.mewcode.evolution.governance.SessionDataGovernance governance();
    Map<String, PluginStatus> pluginStatuses();
    Map<String, PluginDescriptor> pluginDescriptors();
    java.util.List<CommandContribution> commandContributions();
}
