package com.codepilot.eval.ab;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkillAbEvaluationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path temporaryDirectory;

    @Test
    void dryRunCreatesFrozenPlanAndCostReportWithoutExecutingModel() throws Exception {
        Path manifest = Path.of("eval/skill-ab/fixture-manifest.json").toAbsolutePath();
        Path output = temporaryDirectory.resolve("report");
        SkillAbEvaluation.main(new String[]{
                "--experiment-id", "fixture-ab-v1",
                "--manifest", manifest.toString(),
                "--lane", "all",
                "--skill-version", "a".repeat(64),
                "--seed", "42",
                "--round", "1",
                "--output", output.toString(),
                "--dry-run"
        });

        Path root = output.resolve("fixture-ab-v1");
        assertTrue(Files.isRegularFile(root.resolve("run-plan.json")));
        var preflight = JSON.readTree(root.resolve("preflight.json").toFile());
        assertEquals(6, preflight.path("run_count").asInt());
        assertFalse(preflight.path("paid_run_approved").asBoolean());
        assertFalse(Files.exists(root.resolve("summary.json")));
    }

    @Test
    void fixtureExecutionCalculatesPassTokenAndNegativeTransferFromRawRows() throws Exception {
        Path manifest = Path.of("eval/skill-ab/fixture-manifest.json").toAbsolutePath();
        Path output = temporaryDirectory.resolve("report");
        SkillAbEvaluation.main(new String[]{
                "--experiment-id", "fixture-ab-v1",
                "--manifest", manifest.toString(),
                "--lane", "all",
                "--skill-version", "a".repeat(64),
                "--seed", "42",
                "--output", output.toString()
        });

        var summary = JSON.readTree(output.resolve("fixture-ab-v1/summary.json").toFile());
        assertEquals(2, summary.path("lanes").path("no-skill").path("tasks").asInt());
        assertEquals(50.0, summary.path("lanes").path("no-skill").path("pass_at_1_percent").asDouble());
        assertEquals(0, summary.path("paired").path("pinned-skill_vs_no_skill")
                .path("negative_transfer").asInt());
        assertEquals(1, summary.path("paired").path("discoverable-skill_vs_no_skill")
                .path("negative_transfer").asInt());
    }

    @Test
    void resumeRejectsCheckpointFromDifferentConfiguration() throws Exception {
        Path manifest = Path.of("eval/skill-ab/fixture-manifest.json").toAbsolutePath();
        Path output = temporaryDirectory.resolve("report");
        String[] initial = {"--experiment-id", "fixture-ab-v1", "--manifest", manifest.toString(),
                "--lane", "no-skill", "--seed", "42", "--output", output.toString()};
        SkillAbEvaluation.main(initial);

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> SkillAbEvaluation.main(new String[]{
                "--experiment-id", "fixture-ab-v1", "--manifest", manifest.toString(),
                "--lane", "no-skill", "--seed", "43", "--output", output.toString(), "--resume"}));
        assertTrue(failure.getMessage().contains("fingerprint conflict"));
    }

    @Test
    void pairedSummaryDoesNotTreatFastFailureAsSolvedTaskEfficiency() {
        List<Map<String, Object>> rows = List.of(
                row("t", "no-skill", true, 1000),
                row("t", "pinned-skill", false, 10));
        Map<String, Object> summary = SkillAbEvaluation.summarize(rows, "x", "f", true);
        Map<?, ?> lanes = (Map<?, ?>) summary.get("lanes");
        Map<?, ?> pinned = (Map<?, ?>) lanes.get("pinned-skill");
        assertNull(pinned.get("tokens_per_solved_task"));
        Map<?, ?> paired = (Map<?, ?>) summary.get("paired");
        Map<?, ?> comparison = (Map<?, ?>) paired.get("pinned-skill_vs_no_skill");
        assertEquals(-100.0, comparison.get("pass_at_1_difference_percent_points"));
    }

    private static Map<String, Object> row(String task, String lane, boolean passed, long tokens) {
        return Map.of("task_id", task, "round", 1, "lane", lane, "passed", passed,
                "total_tokens", tokens, "agent_elapsed_ms", 1, "end_to_end_elapsed_ms", 2, "tool_calls", 1);
    }
}
