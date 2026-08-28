package com.codepilot.session.event;

import java.util.Set;

/** Stable on-disk event names. Java class names are deliberately not part of the protocol. */
public final class EventTypes {
    public static final String SESSION_STARTED = "session/started";
    public static final String SESSION_RESUMED = "session/resumed";
    public static final String SESSION_ENDED = "session/ended";
    public static final String TURN_STARTED = "turn/started";
    public static final String TURN_ENDED = "turn/ended";
    public static final String STEP_STARTED = "step/started";
    public static final String STEP_ENDED = "step/ended";
    public static final String REQUEST_HEADER = "request/header";
    public static final String REQUEST_CONTEXT = "request/context";
    public static final String USER_MESSAGE = "user/message";
    public static final String CONTEXT_INJECTED = "context/injected";
    public static final String ASSISTANT_CHUNK = "assistant/chunk";
    public static final String ASSISTANT_MESSAGE = "assistant/message";
    public static final String TOOL_CALL = "tool/call";
    public static final String TOOL_RESULT = "tool/result";
    public static final String PERMISSION_REQUESTED = "permission/requested";
    public static final String PERMISSION_RESOLVED = "permission/resolved";
    public static final String SKILL_INVOKED = "skill/invoked";
    public static final String SKILL_OUTCOME = "skill/outcome";
    public static final String PLAN_CHANGED = "plan/changed";
    public static final String TODO_CHANGED = "todo/changed";
    public static final String SUBAGENT_CREATED = "subagent/created";
    public static final String SUBAGENT_STATUS = "subagent/status";
    public static final String SUBAGENT_COMPLETED = "subagent/completed";
    public static final String COMPACTION_STARTED = "compaction/started";
    public static final String COMPACTION_SUMMARY = "compaction/summary";
    public static final String COMPACTION_ENDED = "compaction/ended";
    public static final String TOOL_RESULT_REPLACED = "tool-result/replaced";
    public static final String REQUEST_FAILED = "request/failed";
    public static final String REQUEST_RETRIED = "request/retried";
    public static final String TOOL_METRIC = "tool/metric";
    public static final String USAGE_REPORTED = "usage/reported";
    public static final String MEMORY_RECALL_DEGRADED = "memory/recall-degraded";
    public static final String MEMORY_JOB_CREATED = "memory/job-created";
    public static final String MEMORY_JOB_COMPLETED = "memory/job-completed";
    public static final String MEMORY_JOB_FAILED = "memory/job-failed";
    public static final String MEMORY_CANDIDATE_CREATED = "memory/candidate-created";
    public static final String MEMORY_ACTIVATED = "memory/activated";
    public static final String MEMORY_SUPERSEDED = "memory/superseded";
    public static final String MEMORY_RETRACTED = "memory/retracted";
    public static final String MEMORY_RECALL_COMPLETED = "memory/recall-completed";
    public static final String MEMORY_CONTEXT_INJECTED = "memory/context-injected";
    public static final String MEMORY_MAINTENANCE_COMPLETED = "memory/maintenance-completed";
    public static final String MEMORY_MIGRATION_COMPLETED = "memory/migration-completed";

    public static final Set<String> KNOWN = Set.of(
            SESSION_STARTED, SESSION_RESUMED, SESSION_ENDED,
            TURN_STARTED, TURN_ENDED, STEP_STARTED, STEP_ENDED,
            REQUEST_HEADER, REQUEST_CONTEXT, USER_MESSAGE, CONTEXT_INJECTED,
            ASSISTANT_CHUNK, ASSISTANT_MESSAGE, TOOL_CALL, TOOL_RESULT,
            PERMISSION_REQUESTED, PERMISSION_RESOLVED, SKILL_INVOKED, SKILL_OUTCOME,
            PLAN_CHANGED, TODO_CHANGED, SUBAGENT_CREATED, SUBAGENT_STATUS,
            SUBAGENT_COMPLETED, COMPACTION_STARTED, COMPACTION_SUMMARY,
            COMPACTION_ENDED, TOOL_RESULT_REPLACED, REQUEST_FAILED,
            REQUEST_RETRIED, TOOL_METRIC, USAGE_REPORTED, MEMORY_RECALL_DEGRADED,
            MEMORY_JOB_CREATED, MEMORY_JOB_COMPLETED, MEMORY_JOB_FAILED,
            MEMORY_CANDIDATE_CREATED, MEMORY_ACTIVATED, MEMORY_SUPERSEDED,
            MEMORY_RETRACTED, MEMORY_RECALL_COMPLETED, MEMORY_CONTEXT_INJECTED,
            MEMORY_MAINTENANCE_COMPLETED, MEMORY_MIGRATION_COMPLETED);

    public static final Set<String> OBSERVATIONAL = Set.of(
            ASSISTANT_CHUNK, TOOL_METRIC, USAGE_REPORTED, MEMORY_RECALL_DEGRADED,
            MEMORY_RECALL_COMPLETED, MEMORY_CONTEXT_INJECTED,
            MEMORY_MAINTENANCE_COMPLETED, MEMORY_MIGRATION_COMPLETED);

    private EventTypes() { }
}
