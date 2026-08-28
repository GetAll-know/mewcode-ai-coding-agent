package com.codepilot.evolution.canary;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SkillEvaluatorTest {
    @TempDir Path tempDir;

    @Test
    void objectiveSignalsAndSanitizedOptionalJudgeAreVersionAttributed() throws Exception {
        var log = new InMemorySessionEventLog("session");
        var r = new SessionEventRecorder(log);
        r.userMessage("token=super-secret-value");
        r.toolCall("1", "Bash", Map.of("command", "test"));
        r.toolCall("2", "Bash", Map.of("command", "test"));
        r.toolResult("1", "Bash", "BUILD SUCCESSFUL", false, 20);
        r.retry("retry", 0);
        r.usage(1000, 100, 0, 0);
        r.record(EventTypes.SESSION_ENDED, false, Map.of("status", "completed"));
        var evidence = new AtomicReference<String>();
        var config = new CanaryConfig(true, false, .2, 1, Duration.ofDays(1),
                EvaluationWeights.defaults(), true);
        var route = new CanaryRoute("v1", CanaryRoute.Lane.STAGING, "test");
        var evaluation = new SkillEvaluator().evaluate("session", "demo", route, log.events(), config,
                prompt -> { evidence.set(prompt); return 1; });
        assertTrue(evaluation.signals().validationPassed());
        assertEquals(1, evaluation.signals().duplicateToolCalls());
        assertEquals(1, evaluation.signals().retries());
        assertTrue(evaluation.redactionHits() > 0);
        assertFalse(evidence.get().contains("super-secret-value"));
        assertEquals("v1", evaluation.versionId());

        var store = new CanaryEvaluationStore(tempDir.resolve("evaluations.jsonl"));
        assertTrue(store.append(evaluation));
        assertFalse(store.append(evaluation));
        assertEquals(1, store.list().size());
    }

    @Test
    void aggregatesErrorsTimeoutCancellationTokensValidationAndUserCorrectionConservatively() throws Exception {
        var log = new InMemorySessionEventLog("failed-session");
        var r = new SessionEventRecorder(log);
        r.userMessage("不对，重新来");
        r.toolCall("1", "Bash", Map.of("command", "test"));
        r.toolResult("1", "Bash", "timeout: BUILD FAILED; permission denied", true, 20);
        r.usage(20, 5, 0, 0);
        r.record(EventTypes.SESSION_ENDED, false, Map.of("status", "cancelled"));
        var signals = new OutcomeSignalAggregator().aggregate(log.events());
        assertEquals(1, signals.toolErrors());
        assertEquals(1, signals.toolTimeouts());
        assertTrue(signals.cancelled());
        assertTrue(signals.validationFailed());
        assertTrue(signals.userRejected());
        assertTrue(signals.safetyFailure());
        assertEquals(25, signals.inputTokens() + signals.outputTokens());
    }
}
