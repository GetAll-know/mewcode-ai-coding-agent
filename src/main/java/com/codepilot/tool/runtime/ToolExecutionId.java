package com.codepilot.tool.runtime;

import java.util.UUID;

public record ToolExecutionId(UUID value) {
    public ToolExecutionId {
        if (value == null) throw new IllegalArgumentException("execution id is required");
    }

    public static ToolExecutionId create() { return new ToolExecutionId(UUID.randomUUID()); }

    @Override public String toString() { return value.toString(); }
}
