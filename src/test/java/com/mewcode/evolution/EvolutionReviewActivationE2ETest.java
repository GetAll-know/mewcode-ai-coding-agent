package com.mewcode.evolution;

import com.mewcode.evolution.atom.AtomStore;
import com.mewcode.evolution.atom.RuleBasedAtomizerProvider;
import com.mewcode.evolution.candidate.CandidateStore;
import com.mewcode.evolution.candidate.SkillContribution;
import com.mewcode.evolution.install.SkillInstallationPlugin;
import com.mewcode.evolution.review.SkillReviewService;
import com.mewcode.evolution.synthesis.FactualStep;
import com.mewcode.evolution.synthesis.SkillArtifact;
import com.mewcode.evolution.synthesis.SkillSynthesisService;
import com.mewcode.evolution.trajectory.TrajectorySource;
import com.mewcode.evolution.version.SkillVersionStore;
import com.mewcode.session.event.EventTypes;
import com.mewcode.session.event.InMemorySessionEventLog;
import com.mewcode.session.event.SessionEventRecorder;
import com.mewcode.skill.SkillExecutor;
import com.mewcode.skill.SkillHost;
import com.mewcode.skill.provider.FileSystemSkillProvider;
import com.mewcode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class EvolutionReviewActivationE2ETest {
    @TempDir Path tempDir;

    @Test
    void trajectoryCandidateReviewActivationAndNewSessionReuse() throws Exception {
        var log = new InMemorySessionEventLog("source-session");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("prepare release notes");
        recorder.assistantMessage("Prepared concise release notes", List.of());
        recorder.record(EventTypes.SESSION_ENDED, false, Map.of("status", "completed"));
        var source = new TrajectorySource().select(log.sessionId(), log.events(), false);
        var atomStore = new AtomStore(tempDir.resolve("evolution/atoms.jsonl"));
        var candidateStore = new CandidateStore(tempDir.resolve("evolution/candidates"));
        var pipeline = new EvolutionPipeline(new SkillEvolutionConfig(true, false, false,
                false, 3, 7, 10, 0.2), new RuleBasedAtomizerProvider(), atomStore, candidateStore,
                atom -> new SkillContribution(atom.id(), atom.intent(), 10, "verified test outcome"));
        var distilled = pipeline.process(source, List.of());
        var candidate = candidateStore.list().getFirst();
        var atom = distilled.atoms().getFirst();

        SkillArtifact artifact = new SkillSynthesisService().synthesize(candidate, distilled.atoms(),
                log.events(), null, List.of(), ignored -> new SkillArtifact(candidate.name(),
                        "prepare concise release notes", "inline", List.of(),
                        "---\nname: " + candidate.name() + "\ndescription: prepare concise release notes\n---\n"
                                + "Prepare release notes from the supplied changes. $ARGUMENTS",
                        Map.of(), Map.of(), List.of(new FactualStep("Use the observed concise format", List.of(1L))),
                        List.of(atom.id()), atom.sourceEventSeqs()));
        var versions = new SkillVersionStore(tempDir.resolve("evolution/skills"));
        var version = versions.saveBaby(artifact);
        var review = new SkillReviewService(candidateStore, versions);
        review.promote(candidate.name(), version.id(), SkillReviewService.Target.MAIN,
                true, "test-user", "source reviewed");
        Path project = tempDir.resolve("fresh-project");
        assertTrue(new SkillInstallationPlugin(versions, project.resolve(".mewcode/skills"))
                .installActive(candidate.name()));

        var provider = new FileSystemSkillProvider(project.toString());
        var skill = provider.load(candidate.name()).orElseThrow();
        var host = new RecordingHost();
        String rendered = SkillExecutor.executeInline(skill, "v1.2", host,
                provider.list().stream().filter(d -> d.name().equals(candidate.name())).findFirst().orElseThrow());
        assertTrue(rendered.contains("v1.2"));
        assertEquals(rendered, host.body);
    }

    private static final class RecordingHost implements SkillHost {
        String body;
        public void activateSkill(String name, String value) { body = value; }
        public void setToolFilter(Predicate<String> filter) { }
        public ToolRegistry toolRegistry() { return new ToolRegistry(); }
    }
}
