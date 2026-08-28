package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.EvolutionStatusService;
import com.codepilot.evolution.command.EvolutionCommands;
import com.codepilot.evolution.command.GovernanceCommands;
import com.codepilot.evolution.governance.SessionDataGovernance;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.CapabilityKey;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.CapabilityOffer;
import com.codepilot.runtime.plugin.CapabilityRequirement;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.spi.CommandContribution;
import com.codepilot.runtime.spi.CommandContributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Contributes Skill Evolution and governance commands without coupling them to the TUI. */
public final class EvolutionCommandPlugin implements CodePilotPlugin, CommandContributor {
    private final SkillReviewService review;
    private final SkillInstallationPlugin installer;
    private final EvolutionStatusService status;
    private final SessionDataGovernance governance;
    private final int retentionDays;
    private final com.codepilot.evolution.review.SkillRegenerationService regeneration;

    public EvolutionCommandPlugin(SkillReviewService review, SkillInstallationPlugin installer,
                                  EvolutionStatusService status, SessionDataGovernance governance,
                                  int retentionDays) {
        this.review=review; this.installer=installer; this.status=status;
        this.governance=governance; this.retentionDays=retentionDays; this.regeneration=null;
    }

    public EvolutionCommandPlugin(SkillReviewService review, SkillInstallationPlugin installer,
                                  EvolutionStatusService status, SessionDataGovernance governance,
                                  int retentionDays,
                                  com.codepilot.evolution.review.SkillRegenerationService regeneration) {
        this.review=review; this.installer=installer; this.status=status;
        this.governance=governance; this.retentionDays=retentionDays; this.regeneration=regeneration;
    }

    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("evolution-commands", "1.0.0",
                Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        new CapabilityKey(CommandContributor.class, id()), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(
                                com.codepilot.runtime.spi.SkillInstallationService.class)),
                        CapabilityRequirement.required(CapabilityKey.of(
                                com.codepilot.evolution.job.DistillationWorkerControl.class)),
                        CapabilityRequirement.required(CapabilityKey.of(
                                SessionDataGovernance.class)))));
    }

    @Override public Registration mount(PluginContext context) {
        return context.registerProvider(CommandContributor.class, id(), this);
    }

    @Override public String id() { return "evolution"; }
    @Override public int order() { return 200; }
    @Override public List<CommandContribution> commands() {
        var result = new ArrayList<CommandContribution>();
        result.addAll(EvolutionCommands.contributions(review, installer, status, regeneration));
        result.addAll(GovernanceCommands.contributions(governance, retentionDays));
        return List.copyOf(result);
    }
}
