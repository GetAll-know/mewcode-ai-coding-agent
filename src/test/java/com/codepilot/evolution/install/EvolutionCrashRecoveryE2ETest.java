package com.codepilot.evolution.install;

import com.codepilot.evolution.EvolutionPipeline;
import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.atom.RuleBasedAtomizerProvider;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.job.DistillationJobStatus;
import com.codepilot.evolution.job.DistillationJobStore;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.synthesis.AutomaticSkillGenerationService;
import com.codepilot.evolution.synthesis.RuleBasedSkillSynthesizer;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.evolution.trajectory.TrajectorySanitizer;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EvolutionCrashRecoveryE2ETest {
    @TempDir Path temp;

    @Test
    void restartsAcrossQueueRedactionGenerationSaveAndInstallBoundaries() throws Exception {
        Path jobsPath = temp.resolve("jobs.jsonl");
        Path atomsPath = temp.resolve("atoms.jsonl");
        Path candidatesPath = temp.resolve("candidates");
        Path versionsPath = temp.resolve("versions");
        Path installedPath = temp.resolve("installed");
        var config = new SkillEvolutionConfig(true, true, false, false, 5, 7, 7, 0.2);
        var raw = events();

        var jobs = new DistillationJobStore(jobsPath);
        var created = jobs.create(raw.sessionId(), "session:pipeline:policy", 5);
        jobs = new DistillationJobStore(jobsPath); // crash immediately after durable enqueue
        assertEquals(created.id(), jobs.claim(Duration.ofSeconds(30)).orElseThrow().id());

        var source = new TrajectorySource().select(raw.sessionId(), raw.events(), false);
        var sanitized = new TrajectorySanitizer().sanitize(source, new SecretRedactor()).trajectory();
        assertFalse(sanitized.events().toString().contains("sk-123"));
        jobs.fail(created.id(), "simulated crash after redaction");

        jobs = new DistillationJobStore(jobsPath);
        jobs.claim(Duration.ofSeconds(30)).orElseThrow();
        var atoms = new AtomStore(atomsPath);
        var candidates = new CandidateStore(candidatesPath);
        var result = new EvolutionPipeline(config, new RuleBasedAtomizerProvider(), atoms, candidates, null)
                .process(sanitized, List.of());
        var versions = new SkillVersionStore(versionsPath);
        var review = new SkillReviewService(candidates, versions);
        var crashingGenerator = new AutomaticSkillGenerationService(config, atoms, versions, review,
                context -> { throw new IOException("simulated synthesizer process loss"); });
        var generationAttempt = result;
        assertThrows(IOException.class, () -> crashingGenerator.generate(
                generationAttempt, ignored -> sanitized.events(), List.of("ReadFile")));
        jobs.fail(created.id(), "simulated crash during generation");

        jobs = new DistillationJobStore(jobsPath);
        jobs.claim(Duration.ofSeconds(30)).orElseThrow();
        atoms = new AtomStore(atomsPath);
        candidates = new CandidateStore(candidatesPath);
        result = new EvolutionPipeline(config, new RuleBasedAtomizerProvider(), atoms, candidates, null)
                .process(sanitized, List.of());
        versions = new SkillVersionStore(versionsPath);
        review = new SkillReviewService(candidates, versions);
        var generated = new AutomaticSkillGenerationService(config, atoms, versions, review,
                new RuleBasedSkillSynthesizer()).generate(
                result, ignored -> sanitized.events(), List.of("ReadFile"));
        assertEquals(1, generated.size());
        jobs.fail(created.id(), "simulated crash after version save");

        jobs = new DistillationJobStore(jobsPath);
        jobs.claim(Duration.ofSeconds(30)).orElseThrow();
        versions = new SkillVersionStore(versionsPath);
        String skill = generated.getFirst().skillName();
        String version = generated.getFirst().id();
        new SkillReviewService(new CandidateStore(candidatesPath), versions).promote(
                skill, version, SkillReviewService.Target.MAIN, true, "test", "approved");
        var failedInstaller = new SkillInstallationPlugin(versions, installedPath,
                (from, to) -> { throw new IOException("simulated install process loss"); });
        assertThrows(IllegalStateException.class, () -> failedInstaller.install(skill, version));
        assertFalse(Files.exists(installedPath.resolve(skill)));
        jobs.fail(created.id(), "simulated crash during install");

        jobs = new DistillationJobStore(jobsPath);
        jobs.claim(Duration.ofSeconds(30)).orElseThrow();
        assertTrue(new SkillInstallationPlugin(new SkillVersionStore(versionsPath), installedPath)
                .installActive(skill));
        jobs.complete(created.id());

        var recovered = new DistillationJobStore(jobsPath);
        assertEquals(DistillationJobStatus.SUCCEEDED, recovered.statuses().getFirst().status());
        var recoveredVersions = new SkillVersionStore(versionsPath);
        assertEquals(version, recoveredVersions.manifest(skill).main());
        try (var paths = Files.list(versionsPath.resolve(skill).resolve("versions"))) {
            assertEquals(1, paths.filter(Files::isDirectory).count());
        }
        assertTrue(Files.isRegularFile(installedPath.resolve(skill).resolve("SKILL.md")));
    }

    private static InMemorySessionEventLog events() throws Exception {
        var log = new InMemorySessionEventLog("crash-session");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("inspect config api_key=sk-1234567890abcdefghijkl");
        recorder.toolCall("call", "ReadFile", Map.of("path", "config.yaml"));
        recorder.toolResult("call", "ReadFile", "ok", false, 1);
        recorder.sessionEnded("completed");
        return log;
    }
}
