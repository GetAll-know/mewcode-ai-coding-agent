package com.codepilot.prompt;

/** Single deterministic authority order consumed by prompt assembly and historical memory. */
public final class InstructionPolicy {
    private InstructionPolicy() { }

    public enum Source {
        HOST_SECURITY,
        CURRENT_INSTRUCTIONS,
        PROJECT_MEMORY,
        USER_MEMORY,
        HISTORICAL_MEMORY,
        TOOL_CONTEXT,
        WORKFLOW
    }

    public static int order(Source source) {
        if (source == null) throw new IllegalArgumentException("instruction source is required");
        return switch (source) {
            case HOST_SECURITY -> 0;
            case CURRENT_INSTRUCTIONS -> 100;
            case PROJECT_MEMORY -> 200;
            case USER_MEMORY -> 210;
            case HISTORICAL_MEMORY -> 220;
            case TOOL_CONTEXT -> 300;
            case WORKFLOW -> 400;
        };
    }
}
