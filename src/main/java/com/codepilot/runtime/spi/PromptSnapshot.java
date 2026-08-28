package com.codepilot.runtime.spi;

import java.util.List;

public record PromptSnapshot(String text, List<String> contributorIds) {
    public PromptSnapshot {
        text = text == null ? "" : text;
        contributorIds = contributorIds == null ? List.of() : List.copyOf(contributorIds);
    }
}
