package com.codepilot.prompt.assembly;

public final class PromptAssemblyException extends IllegalStateException {
    public PromptAssemblyException(String contributorId, Throwable cause) {
        super("Required context contributor failed: " + contributorId, cause);
    }
}
