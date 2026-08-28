package com.codepilot.subagent.provider;

public interface SubAgentProvider {
    SubAgentProviderDescriptor descriptor();
    SubAgentResult start(SubAgentStartRequest request);

    default void validate(SubAgentStartRequest request) {
        var descriptor = descriptor();
        if (!descriptor.modes().contains(request.mode()))
            throw new SubAgentCapabilityException("SubAgent provider '" + descriptor.id()
                    + "' does not support mode: " + request.mode());
        if (request.depth() > descriptor.maxDepth())
            throw new SubAgentCapabilityException("SubAgent depth exceeds provider limit: " + request.depth());
        if ("worktree".equals(request.isolation())
                && !descriptor.capabilities().contains(SubAgentCapability.WORKTREE))
            throw new SubAgentCapabilityException("SubAgent provider does not support worktree isolation");
        if (request.structuredOutput()
                && !descriptor.capabilities().contains(SubAgentCapability.STRUCTURED_OUTPUT))
            throw new SubAgentCapabilityException("SubAgent provider does not support structured output");
        if (!request.continuationId().isEmpty()
                && !descriptor.capabilities().contains(SubAgentCapability.CONTINUATION))
            throw new SubAgentCapabilityException("SubAgent provider does not support continuation");
        if (request.cancellationToken().isCancelled())
            throw new SubAgentCapabilityException("SubAgent start cancelled before creation");
    }
}
