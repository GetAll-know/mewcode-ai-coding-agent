package com.codepilot.llm.provider;

public final class UnsupportedLlmCapabilityException extends IllegalStateException {
    public UnsupportedLlmCapabilityException(String providerId, String capability) {
        super("LLM provider '" + providerId + "' does not support capability: " + capability);
    }
}
