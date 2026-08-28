package com.codepilot.prompt.assembly;

public record PromptSection(
        String id,
        int order,
        int maxChars,
        Target target,
        String content
) {
    public enum Target { SYSTEM, CONTEXT }

    public PromptSection {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("prompt section id is required");
        if (maxChars < 1) throw new IllegalArgumentException("prompt section budget must be positive: " + id);
        if (target == null) throw new IllegalArgumentException("prompt section target is required: " + id);
        content = content == null ? "" : content.strip();
    }

    public String budgetedContent() {
        if (content.length() <= maxChars) return content;
        return content.substring(0, maxChars) + "\n... (section truncated: " + id + ")";
    }
}
