package com.codepilot.subagent.provider;

import com.codepilot.subagent.SubAgentSpec;
import com.codepilot.tool.runtime.CancellationToken;

public record SubAgentStartRequest(
        SubAgentMode mode,
        SubAgentSpec spec,
        String description,
        String prompt,
        String model,
        String isolation,
        String teamName,
        int depth,
        boolean structuredOutput,
        String continuationId,
        CancellationToken cancellationToken
) {
    public SubAgentStartRequest {
        if (mode == null || spec == null) throw new IllegalArgumentException("subagent mode and spec are required");
        if (description == null || description.isBlank() || prompt == null || prompt.isBlank())
            throw new IllegalArgumentException("subagent description and prompt are required");
        model = model == null ? "" : model;
        isolation = isolation == null ? "" : isolation;
        teamName = teamName == null ? "" : teamName;
        continuationId = continuationId == null ? "" : continuationId;
        cancellationToken = cancellationToken == null ? CancellationToken.none() : cancellationToken;
    }
}
