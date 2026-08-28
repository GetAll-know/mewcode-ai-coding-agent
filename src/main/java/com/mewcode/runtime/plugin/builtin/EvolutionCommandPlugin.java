package com.mewcode.runtime.plugin.builtin;

import com.mewcode.evolution.EvolutionStatusService;
import com.mewcode.evolution.command.EvolutionCommands;
import com.mewcode.evolution.command.GovernanceCommands;
import com.mewcode.evolution.governance.SessionDataGovernance;
import com.mewcode.evolution.install.SkillInstallationPlugin;
import com.mewcode.evolution.review.SkillReviewService;
import com.mewcode.runtime.plugin.MewCodePlugin;
import com.mewcode.runtime.plugin.CapabilityKey;
import com.mewcode.runtime.plugin.CapabilityManifest;
import com.mewcode.runtime.plugin.CapabilityOffer;
import com.mewcode.runtime.plugin.CapabilityRequirement;
import com.mewcode.runtime.plugin.PluginContext;
import com.mewcode.runtime.plugin.PluginDescriptor;
import com.mewcode.runtime.plugin.Registration;
import com.mewcode.runtime.plugin.ScopeType;
import com.mewcode.runtime.spi.CommandContribution;
import com.mewcode.runtime.spi.CommandContributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Contributes Skill Evolution and governance commands without coupling them to the TUI. */
public final class EvolutionCommandPlugin implements MewCodePlugin, CommandContributor {
    private final SkillReviewService review;
    private final SkillInstallationPlugin installer;
    private final EvolutionStatusService status;
    private final SessionDataGovernance governance;
    private final int retentionDays;
    private final com.mewcode.evolution.review.SkillRegenerationService regeneration;

    public EvolutionCommandPlugin(SkillReviewService review, SkillInstallationPlugin installer,
                                  EvolutionStatusService status, SessionDataGovernance governance,
                                  int retentionDays) {
        this.review=review; this.installer=installer; this.status=status;
        this.governance=governance; this.retentionDays=retentionDays; this.regeneration=null;
    }

    public EvolutionCommandPlugin(SkillReviewService review, SkillInstallationPlugin installer,
                                  EvolutionStatusService status, SessionDataGovernance governance,
                                  int retentionDays,
                                  com.mewcode.evolution.review.SkillRegenerationService regeneration) {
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
                                com.mewcode.runtime.spi.SkillInstallationService.class)),
                        CapabilityRequirement.required(CapabilityKey.of(
                                com.mewcode.evolution.job.DistillationWorkerControl.class)),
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
