package com.mewcode.prompt.assembly;

public final class PromptAssemblyException extends IllegalStateException {
    public PromptAssemblyException(String contributorId, Throwable cause) {
        super("Required context contributor failed: " + contributorId, cause);
    }
}
