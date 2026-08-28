package com.codepilot.memory.v2.model;

import java.util.Set;

public final class MemoryEventTypes {
    public static final String CANDIDATE_CREATED = "CandidateCreated";
    public static final String ACTIVATED = "Activated";
    public static final String REVISED = "Revised";
    public static final String EVIDENCE_ATTACHED = "EvidenceAttached";
    public static final String EVIDENCE_REMOVED = "EvidenceRemoved";
    public static final String SUPERSEDED = "Superseded";
    public static final String RETRACTED = "Retracted";
    public static final String ARCHIVED = "Archived";
    public static final String USAGE_OBSERVED = "UsageObserved";
    public static final String FEEDBACK_RECORDED = "FeedbackRecorded";
    public static final String TASK_COOCCURRENCE_OBSERVED = "TaskCooccurrenceObserved";

    private static final Set<String> REQUIRED = Set.of(CANDIDATE_CREATED, ACTIVATED, REVISED,
            EVIDENCE_ATTACHED, EVIDENCE_REMOVED, SUPERSEDED, RETRACTED, ARCHIVED,
            USAGE_OBSERVED, FEEDBACK_RECORDED, TASK_COOCCURRENCE_OBSERVED);

    private MemoryEventTypes() {}

    public static boolean isKnown(String eventType) {
        return REQUIRED.contains(eventType);
    }
}
