package com.codepilot.runtime;

import com.codepilot.evolution.EvolutionStatusService;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.llm.LlmClient;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.plugin.builtin.ApplicationToolsPlugin;
import com.codepilot.runtime.spi.*;

import java.util.Map;

/** Profile-scoped extension of the stable application facade. */
public interface ProfileApplicationRuntime extends ApplicationRuntime {
    RuntimeEventBus events();
    DynamicPluginRuntime dynamicPlugins();
    com.codepilot.memory.v2.api.MemoryService memoryV2();
    LlmClient llm();
    LlmClientFactory llmFactory();
    PermissionChecker permissions();
    com.codepilot.hook.HookEngine hooks();
    SkillExecutionService skillExecution();
    McpConnector mcp();
    ApplicationToolsPlugin.Services applicationTools();
    com.codepilot.session.event.SessionEventRecorder openSession(String sessionId,
                                                               boolean recover) throws Exception;
    void closeSession(String sessionId) throws Exception;
    com.codepilot.agent.Agent createAgent(String sessionId) throws Exception;
    EvolutionStatusService evolutionStatus();
    SkillReviewService review();
    SkillInstallationPlugin installer();
    com.codepilot.evolution.governance.SessionDataGovernance governance();
    Map<String, PluginStatus> pluginStatuses();
    Map<String, PluginDescriptor> pluginDescriptors();
    java.util.List<CommandContribution> commandContributions();
}
