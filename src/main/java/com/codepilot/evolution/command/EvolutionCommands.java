package com.codepilot.evolution.command;

import com.codepilot.command.Command;
import com.codepilot.command.CommandRegistry;
import com.codepilot.evolution.EvolutionStatusService;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.review.SkillRegenerationService;
import com.codepilot.runtime.spi.CommandContribution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class EvolutionCommands {
    private EvolutionCommands() { }
    public static void register(CommandRegistry registry, SkillReviewService review,
                                SkillInstallationPlugin installer, EvolutionStatusService status) {
        contributions(review, installer, status).forEach(value ->
                registry.register(value.command(), value.handler()));
    }
    public static List<CommandContribution> contributions(SkillReviewService review,
                                                           SkillInstallationPlugin installer,
                                                           EvolutionStatusService status) {
        return contributions(review, installer, status, null);
    }
    public static List<CommandContribution> contributions(SkillReviewService review,
                                                           SkillInstallationPlugin installer,
                                                           EvolutionStatusService status,
                                                           SkillRegenerationService regeneration) {
        var commands = new ArrayList<CommandContribution>();
        local(commands, "skill-review", "List Skill candidates", args -> {
            var values = review.candidates();
            if (values.isEmpty()) return "No Skill candidates.";
            var out = new StringBuilder("Skill candidates:\n");
            values.forEach(c -> out.append("  ").append(c.id()).append(" ").append(c.name())
                    .append(" status=").append(c.status()).append(" score=").append(c.cumulativeScore())
                    .append(" atoms=").append(c.contributions().stream().map(x -> x.atomId()).toList()).append('\n'));
            return out.toString();
        });
        local(commands, "skill-diff", "Diff two exact Skill versions", args -> {
            String[] p = words(args); require(p, 3, "Usage: /skill-diff <skill> <left-version> <right-version>");
            return review.diff(p[0], p[1], p[2]);
        });
        local(commands, "skill-inspect", "Inspect one exact Skill version", args -> {
            String[] p = words(args); require(p, 2, "Usage: /skill-inspect <skill> <version>");
            var value = review.inspect(p[0], p[1]);
            return "Skill version " + value.skillName() + " " + value.versionId()
                    + "\n  sourceHash=" + value.sourceHash()
                    + "\n  sourceAtoms=" + value.sourceAtomIds()
                    + " sourceEvents=" + value.sourceEventSeqs()
                    + "\n  risks=" + value.risks()
                    + "\n  validation=" + value.validation()
                    + "\n  synthesizer=" + value.synthesizer()
                    + " promptVersion=" + value.promptVersion()
                    + " ruleVersion=" + value.ruleVersion();
        });
        local(commands, "skill-promote", "Promote an exact Skill version", args -> {
            String[] p = words(args); requireConfirmed(p, 4,
                    "Usage: /skill-promote <skill> <version> <main|staging> --confirm");
            var target = "main".equals(p[2]) ? SkillReviewService.Target.MAIN
                    : "staging".equals(p[2]) ? SkillReviewService.Target.STAGING : null;
            if (target == null) throw new IllegalArgumentException("target must be main or staging");
            review.promote(p[0], p[1], target, true, "tui-user", "explicit command");
            if (target == SkillReviewService.Target.MAIN) installer.installActive(p[0]);
            return "Promoted " + p[0] + " version " + p[1] + " to " + p[2] + ".";
        });
        local(commands, "skill-reject", "Reject an exact Skill version", args -> {
            String[] p = words(args); requireConfirmed(p, 3,
                    "Usage: /skill-reject <skill> <version> --confirm");
            review.rejectVersion(p[0], p[1], true, "tui-user", "explicit command");
            return "Rejected " + p[0] + " version " + p[1] + ".";
        });
        if (regeneration != null) local(commands, "skill-regenerate",
                "Regenerate an exact candidate with review feedback", args -> {
            String[] p = words(args); requireConfirmed(p, 3,
                    "Usage: /skill-regenerate <candidate-id> <reason> --confirm");
            int confirm = java.util.Arrays.asList(p).indexOf("--confirm");
            if (confirm < 2) throw new IllegalArgumentException("regeneration reason is required");
            String reason = String.join(" ", java.util.Arrays.copyOfRange(p, 1, confirm));
            var version = regeneration.regenerate(p[0], reason, true, "tui-user");
            return "Regenerated candidate " + p[0] + " as version " + version.id() + ".";
        });
        local(commands, "skill-pin", "Pin an exact Skill version", args -> {
            String[] p = words(args); requireConfirmed(p, 3,
                    "Usage: /skill-pin <skill> <version> --confirm");
            review.pin(p[0], p[1], true, "tui-user"); installer.installActive(p[0]);
            return "Pinned " + p[0] + " to " + p[1] + ".";
        });
        local(commands, "skill-disable", "Disable or enable a Skill", args -> {
            String[] p = words(args); requireConfirmed(p, 2,
                    "Usage: /skill-disable <skill> [--enable] --confirm");
            boolean disabled = Arrays.stream(p).noneMatch("--enable"::equals);
            review.disable(p[0], disabled, true, "tui-user");
            return (disabled ? "Disabled " : "Enabled ") + p[0] + ".";
        });
        local(commands, "skill-history", "Show immutable Skill decision history", args -> {
            String[] p = words(args); require(p, 1, "Usage: /skill-history <skill>");
            var history = review.history(p[0]);
            var evaluations = review.evaluations(p[0]);
            var manifest = review.manifest(p[0]);
            if (history.isEmpty() && evaluations.isEmpty() && manifest.sourceAtomIds().isEmpty())
                return "No history for " + p[0] + ".";
            var out = new StringBuilder("sources=").append(manifest.sourceAtomIds()).append('\n');
            evaluations.forEach(e -> out.append(e.time()).append(" evaluation version=")
                    .append(e.versionId()).append(" score=").append(e.score()).append('\n'));
            history.forEach(d -> out.append(d.time()).append(' ').append(d.action()).append(' ')
                    .append(d.versionId()).append(" actor=").append(d.actor()).append(" reason=")
                    .append(d.reason()).append('\n'));
            return out.toString();
        });
        local(commands, "evolution-status", "Show Skill Evolution status and diagnostics", args -> {
            var s = status.status();
            var c = status.config();
            return "Skill Evolution\n  enabled=" + s.enabled() + " autoGenerate=" + s.autoGenerate()
                    + " autoCanary=" + s.autoCanary() + "\n  atoms=" + s.atoms() + " candidates="
                    + s.candidates() + " ready=" + s.readyForReview() + " rejected=" + s.rejected()
                    + "\n  jobs=" + s.jobs() + " retrying=" + s.retryingJobs()
                    + " worker=" + (s.worker().enabled() ? s.worker().paused() ? "paused" : "running" : "disabled")
                    + " live=" + s.worker().liveWorkers() + "/" + s.worker().configuredWorkers()
                    + " active=" + s.worker().activeJobs()
                    + "\n  configSource=" + s.configSource() + " fingerprint=" + s.configFingerprint()
                    + "\n  maxRetries=" + c.maxRetries() + " retryBackoff=" + c.retryBackoff()
                    + " qualityThreshold=" + c.newSkillScoreThreshold()
                    + " promotionThreshold=" + c.candidatePromotionThreshold()
                    + "\n  canaryProbability=" + c.canaryProbability()
                    + " canaryMinSamplesPerLane=" + c.canaryMinSamplesPerLane()
                    + " canaryObservationWindow=" + c.canaryObservationWindow()
                    + " retentionDays=" + c.retentionDays()
                    + " maxTrajectoryEvents=" + c.maxTrajectoryEvents()
                    + "\n  rawTrajectoryRetentionDays=" + c.rawTrajectoryRetentionDays()
                    + " sanitizedTrajectoryRetentionDays=" + c.sanitizedTrajectoryRetentionDays()
                    + " candidateRetentionDays=" + c.candidateRetentionDays()
                    + " auditRetentionDays=" + c.auditRetentionDays()
                    + "\n  userOptOut=" + c.userOptOut() + " projectOptOut=" + c.projectOptOut()
                    + (s.failureReasons().isEmpty() ? "" : " failures=" + s.failureReasons());
        });
        local(commands, "evolution-pause", "Pause new distillation job claims", args -> {
            String[] p=words(args); requireConfirmed(p,1,"Usage: /evolution-pause --confirm");
            status.pauseWorkers();
            return "Paused distillation workers; running jobs will finish.";
        });
        local(commands, "evolution-resume", "Resume distillation job claims", args -> {
            status.resumeWorkers();
            return "Resumed distillation workers.";
        });
        local(commands, "evolution-dead-letter", "List dead-letter distillation jobs", args -> {
            var ids=status.deadLetterJobIds();
            return ids.isEmpty() ? "No dead-letter jobs." : "Dead-letter jobs:\n  "+String.join("\n  ",ids);
        });
        local(commands, "evolution-retry", "Retry one exact dead-letter job", args -> {
            String[] p=words(args); requireConfirmed(p,2,"Usage: /evolution-retry <job-id> --confirm");
            status.retryDeadLetter(p[0]);
            return "Queued retry for distillation job "+p[0]+".";
        });
        return List.copyOf(commands);
    }

    private static void local(List<CommandContribution> commands, String name, String description,
                              CheckedHandler handler) {
        commands.add(new CommandContribution(
                new Command(name, description, new String[]{}, Command.CommandType.LOCAL, false), ctx -> {
            try { return handler.run(ctx.args()); }
            catch (Exception e) { return "Error [" + name + "]: " + com.codepilot.security.SensitiveText.error(e); }
        }));
    }
    private static String[] words(String input) {
        return input == null || input.isBlank() ? new String[0] : input.strip().split("\\s+");
    }
    private static void require(String[] values, int count, String usage) {
        if (values.length < count) throw new IllegalArgumentException(usage);
    }
    private static void requireConfirmed(String[] values, int minimum, String usage) {
        require(values, minimum, usage);
        if (Arrays.stream(values).noneMatch("--confirm"::equals))
            throw new SecurityException("explicit --confirm and exact target version are required. " + usage);
    }
    @FunctionalInterface private interface CheckedHandler { String run(String args) throws Exception; }
}
