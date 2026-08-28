package com.mewcode.llm.provider;

/** Provider features used for fail-fast routing. */
public record LlmCapabilities(
        boolean streaming,
        boolean toolCalling,
        boolean thinking,
        boolean tokenUsage
) { }
