package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.EvolutionStatusService;
import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.governance.SessionDataGovernance;
import com.codepilot.evolution.governance.SessionTombstoneStore;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.job.DistillationCoordinatorPlugin;
import com.codepilot.evolution.job.DistillationJobStore;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.review.SkillRegenerationService;
import com.codepilot.evolution.synthesis.RuleBasedSkillSynthesizer;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.runtime.spi.CommandContributor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EvolutionCommandPluginTest {
    @TempDir Path tempDir;

    @Test
    void registersTypedCommandsThroughThePluginServiceRegistry() throws Exception {
        var config = SkillEvolutionConfig.defaults();
        var versions = new SkillVersionStore(tempDir.resolve("versions"));
        var candidates = new CandidateStore(tempDir.resolve("candidates"));
        var atoms = new AtomStore(tempDir.resolve("atoms.jsonl"));
        var jobs = new DistillationJobStore(tempDir.resolve("jobs.jsonl"));
        var tombstones = new SessionTombstoneStore(tempDir.resolve("tombstones.jsonl"));
        var governance = new SessionDataGovernance(tempDir.resolve("sessions"), tombstones,
                tempDir.resolve("governance-audit.log"));
        var installer = new SkillInstallationPlugin(versions, tempDir.resolve("installed"));
        var coordinator = new DistillationCoordinatorPlugin(config, jobs, null, null);
        var status = new EvolutionStatusService(config, atoms, candidates, jobs,
                coordinator.control(), "test-config", "fingerprint");
        var regeneration = new SkillRegenerationService(config, candidates, atoms, versions,
                new RuleBasedSkillSynthesizer(), "f".repeat(64), ignored -> List.of(), List::of);
        var commands = new EvolutionCommandPlugin(new SkillReviewService(candidates, versions),
                installer, status, governance, 30, regeneration);
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(installer, coordinator,
                    new DataGovernancePlugin(tombstones, governance), commands));
            var contributor = services.providers(scope, CommandContributor.class).get("evolution");
            assertNotNull(contributor);
            assertTrue(contributor.commands().stream()
                    .anyMatch(value -> value.command().name().equals("evolution-status")));
            assertTrue(contributor.commands().stream()
                    .anyMatch(value -> value.command().name().equals("skill-promote")));
            assertTrue(contributor.commands().stream()
                    .anyMatch(value -> value.command().name().equals("skill-regenerate")));
        } finally {
            manager.close();
        }
        assertTrue(services.providers(scope, CommandContributor.class).isEmpty());
    }
}
