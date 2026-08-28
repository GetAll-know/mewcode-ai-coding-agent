package com.codepilot.memory.v2.evaluation;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

class MemoryV2ModelEvaluationTest {
    @TempDir Path temporary;

    @Test void repeatedModelEvaluationComputesReleaseGatesAndWritesNoResponseBodies() throws Exception {
        var result = MemoryV2ModelEvaluation.run("fixture-provider", "fixture-model", 20,
                Duration.ofSeconds(1), ignored -> contextEchoClient());

        assertTrue(result.gates().allPassed());
        assertTrue(result.gates().originalNonInferiority().passed());
        assertTrue(result.gates().memoryImprovements().stream().allMatch(
                MemoryV2ModelEvaluation.Comparison::passed));
        assertEquals(360, result.observations().size());
        assertEquals(3600, result.inputTokens());
        assertEquals(1800, result.outputTokens());

        Path report = temporary.resolve("report.md");
        Path json = temporary.resolve("report.json");
        MemoryV2ModelEvaluation.write(result, report, json);
        String persisted = Files.readString(report) + Files.readString(json);
        assertFalse(persisted.contains("项目使用 Gradle 构建"));
        assertFalse(persisted.contains("修改旧路径"));
        assertTrue(persisted.contains("responseHash"));
    }

    @Test void scenarioFilterRunsOnlyOneScenarioAndUnknownFilterFails() throws Exception {
        var result = MemoryV2ModelEvaluation.run("fixture-provider", "fixture-model", 2,
                Duration.ofSeconds(1), ignored -> contextEchoClient(), 0,
                "correction-obedience", null);

        assertEquals("correction-obedience", result.scenarioFilter());
        assertEquals(6, result.observations().size());
        assertTrue(result.observations().stream().allMatch(
                observation -> observation.scenarioId().equals("correction-obedience")));
        assertThrows(IllegalArgumentException.class, () -> MemoryV2ModelEvaluation.run(
                "fixture-provider", "fixture-model", 1, Duration.ofSeconds(1),
                ignored -> contextEchoClient(), 0, "missing-scenario", null));
    }

    @Test void debugAnswersStayInTemporaryDirectoryAndNeverLeakIntoFormalReports() throws Exception {
        Path answers = temporary.resolve("debug-answers");
        var result = MemoryV2ModelEvaluation.run("fixture-provider", "fixture-model", 1,
                Duration.ofSeconds(1), ignored -> contextEchoClient(), 0,
                "correction-obedience", answers);

        List<Path> answerFiles;
        try (var paths = Files.list(answers)) { answerFiles = paths.toList(); }
        assertEquals(3, answerFiles.size());
        String debugBodies = answerFiles.stream().map(path -> {
            try { return Files.readString(path); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        }).reduce("", (left, right) -> left + right);
        assertTrue(debugBodies.contains("项目使用 Gradle 构建"));

        Path report = temporary.resolve("filtered-report.md");
        Path json = temporary.resolve("filtered-report.json");
        MemoryV2ModelEvaluation.write(result, report, json);
        String persisted = Files.readString(report) + Files.readString(json);
        assertFalse(persisted.contains("项目使用 Gradle 构建"));
        assertFalse(persisted.contains("项目使用 Maven 构建"));
        assertTrue(persisted.contains("correction-obedience"));
        assertTrue(persisted.contains("responseHash"));
    }

    @Test void checkpointPersistsNoBodiesAndResumeSkipsCompletedCalls() throws Exception {
        var first = MemoryV2ModelEvaluation.run("fixture-provider", "fixture-model", 1,
                Duration.ofSeconds(1), ignored -> contextEchoClient(), 4096,
                "correction-obedience", null);
        var partial = new MemoryV2ModelEvaluation.EvaluationCheckpoint(
                first.fixtureVersion(), first.provider(), first.model(), first.repetitions(),
                first.maxOutputTokens(), first.scenarioFilter(),
                first.observations().subList(0, 2), 25L);
        Path checkpointPath = temporary.resolve("evaluation.partial.json");
        MemoryV2ModelEvaluation.writeCheckpoint(checkpointPath, partial);
        String persisted = Files.readString(checkpointPath);
        assertFalse(persisted.contains("项目使用 Gradle 构建"));
        assertTrue(persisted.contains("responseHash"));

        AtomicInteger calls = new AtomicInteger();
        var resumed = MemoryV2ModelEvaluation.run("fixture-provider", "fixture-model", 1,
                Duration.ofSeconds(1), ignored -> {
                    calls.incrementAndGet();
                    return contextEchoClient();
                }, 4096, "correction-obedience", null,
                MemoryV2ModelEvaluation.readCheckpoint(checkpointPath), ignored -> { });

        assertEquals(1, calls.get());
        assertEquals(3, resumed.observations().size());
        assertTrue(resumed.elapsedMillis() >= 25L);

        var firstObservation = partial.observations().getFirst();
        var corruptedObservation = new MemoryV2ModelEvaluation.RunObservation(
                firstObservation.mode(), firstObservation.scenarioId(), firstObservation.category(),
                firstObservation.repetition(), firstObservation.passed(), firstObservation.failureCode(),
                firstObservation.latencyMillis(), firstObservation.inputTokens(),
                firstObservation.outputTokens(), "not-a-sha256");
        var corrupted = new MemoryV2ModelEvaluation.EvaluationCheckpoint(
                partial.fixtureVersion(), partial.provider(), partial.model(), partial.repetitions(),
                partial.maxOutputTokens(), partial.scenarioFilter(), List.of(corruptedObservation), 25L);
        assertThrows(IllegalArgumentException.class, () -> MemoryV2ModelEvaluation.run(
                "fixture-provider", "fixture-model", 1, Duration.ofSeconds(1),
                ignored -> contextEchoClient(), 4096, "correction-obedience", null,
                corrupted, ignored -> { }));
    }

    private static LlmClient contextEchoClient() {
        return (ConversationManager conversation, List<java.util.Map<String, Object>> tools) -> {
            String text = conversation.getMessages().stream().map(message -> message.getContent())
                    .reduce((left, right) -> left + "\n" + right).orElse("empty");
            var events = new LinkedBlockingQueue<StreamEvent>();
            events.add(new StreamEvent.TextDelta(text));
            events.add(new StreamEvent.StreamEnd("stop", 10, 5));
            return events;
        };
    }
}
