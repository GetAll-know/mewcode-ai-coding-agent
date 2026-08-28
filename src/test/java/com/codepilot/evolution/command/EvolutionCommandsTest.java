package com.codepilot.evolution.command;

import com.codepilot.command.CommandContext;
import com.codepilot.command.CommandRegistry;
import com.codepilot.evolution.EvolutionStatusService;
import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.candidate.*;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.version.SkillVersionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.codepilot.evolution.version.SkillVersionStoreTest.artifact;
import static org.junit.jupiter.api.Assertions.*;

class EvolutionCommandsTest {
    @TempDir Path tempDir;

    @Test
    void readCommandsWorkAndEveryWriteRequiresExactTargetAndConfirmation() throws Exception {
        var candidates = new CandidateStore(tempDir.resolve("candidates"));
        candidates.save(new SkillCandidate("candidate", "inspect-config", "d", CandidateStatus.READY_FOR_REVIEW,
                10, List.of(new SkillContribution("atom-a", "inspect", 10, "test"))));
        var atoms = new AtomStore(tempDir.resolve("atoms.jsonl"));
        var versions = new SkillVersionStore(tempDir.resolve("skills"));
        var first = versions.saveBaby(artifact("old"));
        var second = versions.saveBaby(artifact("new"));
        var review = new SkillReviewService(candidates, versions);
        var installer = new SkillInstallationPlugin(versions, tempDir.resolve("installed"));
        var registry = new CommandRegistry();
        EvolutionCommands.register(registry, review, installer,
                new EvolutionStatusService(SkillEvolutionConfig.defaults(), atoms, candidates));

        assertTrue(registry.execute("skill-review", context("")).contains("candidate"));
        assertTrue(registry.execute("skill-diff", context("inspect-config " + first.id() + " " + second.id()))
                .contains("-old"));
        String inspected = registry.execute("skill-inspect", context("inspect-config " + first.id()));
        assertTrue(inspected.contains("sourceAtoms="));
        assertTrue(inspected.contains("risks="));
        assertTrue(inspected.contains("validation="));
        String denied = registry.execute("skill-promote",
                context("inspect-config " + first.id() + " main"));
        assertTrue(denied.contains("--confirm"));
        assertNull(versions.manifest("inspect-config").main());

        String promoted = registry.execute("skill-promote",
                context("inspect-config " + first.id() + " main --confirm"));
        assertTrue(promoted.contains(first.id()));
        assertTrue(Files.isRegularFile(tempDir.resolve("installed/inspect-config/SKILL.md")));
        assertTrue(registry.execute("skill-pin", context("inspect-config " + first.id() + " --confirm"))
                .startsWith("Pinned"));
        assertTrue(registry.execute("skill-disable", context("inspect-config --confirm")).startsWith("Disabled"));
        assertTrue(registry.execute("skill-history", context("inspect-config")).contains("promote-main"));
        String evolutionStatus = registry.execute("evolution-status", context(""));
        assertTrue(evolutionStatus.contains("enabled=false"));
        assertTrue(evolutionStatus.contains("canaryMinSamplesPerLane=10"));
        assertTrue(evolutionStatus.contains("retentionDays=30"));
        assertEquals(com.codepilot.command.Command.CommandType.LOCAL,
                registry.find("skill-promote").orElseThrow().type());
    }

    private static CommandContext context(String args) {
        return new CommandContext(args, ".", "test", () -> "default", () -> 0,
                () -> new int[]{0, 0}, List::of, () -> { }, () -> "", List::of,
                () -> "", () -> "", () -> "");
    }
}
