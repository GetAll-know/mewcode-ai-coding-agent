package com.codepilot.compact.provider;

import com.codepilot.compact.ContextCompactor;

/** Compatibility adapter around the existing compaction implementation. */
public final class ContextCompactorProvider implements CompactionProvider {
    private final ContextCompactor.AutoCompactTrackingState tracking =
            new ContextCompactor.AutoCompactTrackingState();

    @Override
    public Result manage(Request request) {
        int before = request.conversation().size();
        UsageAnchor anchor = request.usageAnchor();
        String message = ContextCompactor.manage(request.conversation(), request.client(),
                request.contextWindow(), request.maxOutput(), request.workDir(), request.sessionId(),
                tracking, request.recovery(), request.toolSchemas(), anchor == null ? null
                        : new ContextCompactor.UsageAnchor(anchor.baselineTokens(), anchor.anchorCount()));
        int after = request.conversation().size();
        boolean compacted = after < before;
        return new Result(message, compacted ? summary(request) : "", compacted, before, after);
    }

    @Override
    public Result force(Request request) {
        int before = request.conversation().size();
        String message = ContextCompactor.forceCompact(request.conversation(), request.client(),
                request.contextWindow(), request.workDir(), request.sessionId(),
                request.recovery(), request.toolSchemas());
        int after = request.conversation().size();
        boolean compacted = after < before;
        return new Result(message, compacted ? summary(request) : "", compacted, before, after);
    }

    private static String summary(Request request) {
        var messages = request.conversation().getMessages();
        return messages.isEmpty() ? "" : messages.getFirst().getContent();
    }
}
