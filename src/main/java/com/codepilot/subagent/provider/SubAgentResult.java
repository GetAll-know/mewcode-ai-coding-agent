package com.codepilot.subagent.provider;

public record SubAgentResult(String output, boolean error, SubAgentHandle handle) {
    public SubAgentResult { output = output == null ? "" : output; }
    public static SubAgentResult success(String output) { return new SubAgentResult(output, false, null); }
    public static SubAgentResult error(String output) { return new SubAgentResult(output, true, null); }
}
