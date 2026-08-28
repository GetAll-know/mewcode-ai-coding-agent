package com.mewcode.runtime;

import com.mewcode.config.HookConfig;
import com.mewcode.config.McpServerConfig;
import com.mewcode.config.ProviderConfig;
import com.mewcode.subagent.SubAgentProgress;
import com.mewcode.teams.TeamManager;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Injected application boundary for creating a configured Profile runtime. */
@FunctionalInterface
public interface ProfileRuntimeLauncher {
    ProfileApplicationRuntime start(Request request) throws Exception;

    record Request(Path workDir, String sessionId, ProviderConfig provider, String systemPrompt,
                   List<McpServerConfig> mcpServers, List<HookConfig> hookConfigs,
                   TeamManager teams, Consumer<SubAgentProgress> progress) {
        public Request {
            if (workDir == null) throw new IllegalArgumentException("work directory is required");
            if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
            if (provider == null) throw new IllegalArgumentException("provider is required");
            systemPrompt = systemPrompt == null ? "" : systemPrompt;
            mcpServers = mcpServers == null ? List.of() : List.copyOf(mcpServers);
            hookConfigs = hookConfigs == null ? List.of() : List.copyOf(hookConfigs);
            teams = teams == null ? new TeamManager() : teams;
        }
    }
}
