package com.codepilot.memory.v2.api;

public record ToolActivity(String name, boolean succeeded) {
    public ToolActivity {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("tool name is required");
    }
}
