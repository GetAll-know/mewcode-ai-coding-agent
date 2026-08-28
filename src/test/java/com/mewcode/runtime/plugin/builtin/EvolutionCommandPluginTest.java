package com.mewcode.runtime.plugin.builtin;

import com.mewcode.evolution.EvolutionStatusService;
import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.evolution.atom.AtomStore;
import com.mewcode.evolution.candidate.CandidateStore;
import com.mewcode.evolution.governance.SessionDataGovernance;
import com.mewcode.evolution.governance.SessionTombstoneStore;
import com.mewcode.evolution.install.SkillInstallationPlugin;
import com.mewcode.evolution.job.DistillationCoordinatorPlugin;
import com.mewcode.evolution.job.DistillationJobStore;
import com.mewcode.evolution.review.SkillReviewService;
import com.mewcode.evolution.review.SkillRegenerationService;
import com.mewcode.evolution.synthesis.RuleBasedSkillSynthesizer;
import com.mewcode.evolution.version.SkillVersionStore;
import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.runtime.spi.CommandContributor;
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
