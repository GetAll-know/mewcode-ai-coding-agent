package com.codepilot.evolution.canary;

import com.codepilot.evolution.atom.OutcomeSignals;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.session.event.SessionEvent;

import java.util.List;

public final class SkillEvaluator {
    public VersionEvaluation evaluate(String sessionId, String skillName, CanaryRoute route,
                                      List<? extends SessionEvent> events, CanaryConfig config,
                                      LlmOutcomeJudge judge) throws Exception {
        OutcomeSignals signals = new OutcomeSignalAggregator().aggregate(events);
        EvaluationWeights w = config.weights();
        double objective = (signals.completed() ? w.completion() : 0)
                + (signals.validationPassed() ? w.validation() : 0)
                + signals.toolErrors() * w.toolError() + signals.toolTimeouts() * w.timeout()
                + (signals.cancelled() ? w.cancellation() : 0) + signals.retries() * w.retry()
                + signals.duplicateToolCalls() * w.duplicate() + (signals.userRejected() ? w.userReject() : 0)
                + ((signals.inputTokens() + signals.outputTokens()) / 1000.0) * w.tokenPerThousand()
                + (signals.durationMillis() / 1000.0) * w.durationPerSecond();
        Double judgeScore = null;
        int hits = 0;
        if (config.llmJudgeEnabled() && judge != null) {
            var redactor = new SecretRedactor();
            var evidence = new StringBuilder();
            for (SessionEvent event : events) {
                String detail = switch (event.type()) {
                    case com.codepilot.session.event.EventTypes.USER_MESSAGE,
                         com.codepilot.session.event.EventTypes.ASSISTANT_MESSAGE ->
                            event.data().path("content").asText("");
                    case com.codepilot.session.event.EventTypes.TOOL_CALL ->
                            "tool=" + event.data().path("name").asText();
                    case com.codepilot.session.event.EventTypes.TOOL_RESULT ->
                            "tool=" + event.data().path("name").asText()
                                    + " error=" + event.data().path("is_error").asBoolean();
                    default -> "";
                };
                if (detail.length() > 500) detail = detail.substring(0, 500);
                var redacted = redactor.redact(event.type() + " " + detail);
                evidence.append(redacted.text()).append('\n'); hits += redacted.hitCount();
            }
            judgeScore = Math.max(-1, Math.min(1, judge.judge(evidence.toString())));
        }
        double total = objective + (judgeScore == null ? 0 : judgeScore * w.judge());
        return new VersionEvaluation(sessionId, skillName, route.versionId(), route.lane(), signals,
                objective, judgeScore, total, w, SecretRedactor.RULE_VERSION, hits);
    }
}
