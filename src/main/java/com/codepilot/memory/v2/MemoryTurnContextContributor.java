package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.runtime.spi.TurnContextContributor;
import com.codepilot.memory.v2.maintenance.MemoryOperationalMetrics;

import java.util.LinkedHashSet;
import java.util.UUID;

public final class MemoryTurnContextContributor implements TurnContextContributor {
    private final MemoryService memory;
    private final MemoryOperationalMetrics metrics;
    public MemoryTurnContextContributor(MemoryService memory) { this(memory, null); }
    public MemoryTurnContextContributor(MemoryService memory, MemoryOperationalMetrics metrics) {
        this.memory = java.util.Objects.requireNonNull(memory);
        this.metrics = metrics;
    }
    @Override public String id() { return "memory"; }
    @Override public int order() {
        return com.codepilot.prompt.InstructionPolicy.order(
                com.codepilot.prompt.InstructionPolicy.Source.HISTORICAL_MEMORY);
    }

    @Override public Contribution contribute(ServiceScope agentScope, Request request) throws Exception {
        var already = new LinkedHashSet<UUID>();
        for (String value : request.alreadyInjectedIds()) {
            try { already.add(UUID.fromString(value)); } catch (IllegalArgumentException ignored) { }
        }
        long started = System.nanoTime();
        MemoryContext context;
        try {
            context = memory.prepareTurn(new MemoryQuery(request.profileId(), request.projectId(),
                    request.agentId(), request.sessionId(), request.turnId(), request.userQuery(),
                    request.workingMemory(), request.recentTools(), already, request.visibleContentHashes(),
                    request.visibleNormalizedKeys(), request.remainingContextTokens(),
                    positiveInt(request.attributes().get("modelContextWindow"))));
        } catch (Exception failure) {
            recordMetrics(started, MemoryOperationalMetrics.DegradationCode.STORE_UNAVAILABLE, false);
            throw failure;
        }
        recordMetrics(started, degradationCode(context.degradedReason()),
                request.remainingContextTokens() > 0
                        && context.tokenCount() >= request.remainingContextTokens());
        var ids = new LinkedHashSet<String>();
        context.memoryIds().forEach(id -> ids.add(id.toString()));
        return new Contribution(context.rendered(), ids, context.tokenCount(),
                context.policyVersion(), context.degradedReason());
    }

    private static int positiveInt(Object value) {
        return value instanceof Number number && number.longValue() > 0
                && number.longValue() <= Integer.MAX_VALUE ? number.intValue() : 0;
    }

    private void recordMetrics(long started, MemoryOperationalMetrics.DegradationCode code,
                               boolean budgetTruncated) {
        if (metrics == null) return;
        metrics.recordRecall(Math.max(0, (System.nanoTime() - started) / 1_000_000),
                code, budgetTruncated, java.time.Instant.now());
    }

    private static MemoryOperationalMetrics.DegradationCode degradationCode(String reason) {
        if (reason == null || reason.isBlank()) return MemoryOperationalMetrics.DegradationCode.NONE;
        if (reason.contains("deadline") || reason.contains("timeout")) {
            return MemoryOperationalMetrics.DegradationCode.DEADLINE;
        }
        if (reason.contains("index") || reason.contains("vector")) {
            return MemoryOperationalMetrics.DegradationCode.INDEX_UNAVAILABLE;
        }
        if (reason.contains("store")) return MemoryOperationalMetrics.DegradationCode.STORE_UNAVAILABLE;
        return MemoryOperationalMetrics.DegradationCode.BUDGET;
    }
}
