// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.teams;

import com.codepilot.llm.LlmClient;
import com.codepilot.tool.ToolRegistry;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Unified dispatcher for teammate spawning across all backends.
 */
public final class SpawnDispatcher {

    public record SpawnConfig(
            TeamManager.Team team,
            String memberName,
            String task,
            String addendum,
            LlmClient client,
            ToolRegistry registry,
            String protocol,
            com.codepilot.config.ProviderConfig providerConfig,
            String workdir,
            com.codepilot.permission.PermissionChecker permissionChecker
    ) {}

    public record SpawnResult(
            TeamManager.TeamMode mode,
            String paneId
    ) {}

    private SpawnDispatcher() {}

    public static SpawnResult spawnTeammate(SpawnConfig config) throws Exception {
        var team = config.team();
        var mode = team.getMode();

        switch (mode) {
            case IN_PROCESS -> {
                var member = team.addMember(config.memberName(), config.client(),
                        config.registry(), config.protocol(), config.providerConfig());
                // Team members are implementation workers. Explicitly select
                // the coding profile because the parent may have an explore or
                // review profile, which can bias a teammate toward inspection.
                member.agent.setProfile(com.codepilot.agent.profile.AgentProfiles.CODING);
                member.agent.setInstructions("You are an implementation teammate. Work directly in the assigned files. "
                        + "Before reporting completion, make the required production or test edits in the current worktree "
                        + "and run a focused validation when practical. Do not stop after inspection or return a plan only. "
                        + "Use at most the first two turns to locate and inspect files, and make the first required edit no later "
                        + "than the third turn. Prefer the smallest complete implementation over broad exploration or speculative "
                        + "refactoring. Respect the file ownership boundaries in your task.");
                member.agent.setToolExecutionPolicy(new com.codepilot.agent.ToolExecutionPolicy(
                        com.codepilot.agent.ToolExecutionPolicy.DEFAULT_MAX_READ_CONCURRENCY,
                        com.codepilot.agent.ToolExecutionPolicy.DEFAULT_TOOL_TIMEOUT,
                        Map.of("Bash", Duration.ofSeconds(600))));
                int childIterations = Integer.getInteger("codepilot.team.childMaxIterations", 10);
                if (childIterations > 0) member.agent.setMaxIterations(childIterations);
                if (config.permissionChecker() != null) {
                    member.agent.setChecker(config.permissionChecker());
                }
                if (config.workdir() != null) {
                    member.agent.setWorkDir(config.workdir());
                }
                member.active = true;
                member.thread = Thread.startVirtualThread(() ->
                        TeammateRunner.runInProcessTeammate(team, member, config.task(), config.addendum()));
                return new SpawnResult(mode, null);
            }
            case TMUX -> {
                // Write task to mailbox so first poll picks it up
                if (config.task() != null && !config.task().isEmpty()) {
                    team.sendMessage(TeammateRunner.LEAD_NAME, config.memberName(), config.task());
                }
                String cliCommand = buildTeammateCLI(team.getName(), config.memberName(), config.workdir());
                String paneId = TmuxBackend.spawnTmuxTeammate(team.getName(), config.memberName(), cliCommand);
                recordExternalMember(team, config.memberName(), paneId);
                return new SpawnResult(mode, paneId);
            }
            default -> throw new IllegalStateException("Unsupported team mode: " + mode);
        }
    }

    /**
     * Builds the shell command for a worker process.
     * Format: cd '<workdir>' && '<codepilot>' --teammate --team-name <t> --agent-name <n>
     */
    public static String buildTeammateCLI(String teamName, String memberName, String workdir) {
        String wd = workdir != null ? workdir : System.getProperty("user.dir");
        // Find codepilot executable (assume it's the current JAR or on PATH)
        String codepilot = ProcessHandle.current().info().command().orElse("codepilot");
        return "cd %s && %s --teammate --team-name %s --agent-name %s".formatted(
                shellQuote(wd), shellQuote(codepilot), shellQuote(teamName), shellQuote(memberName));
    }

    static String shellQuote(String s) {
        if (s.matches("[a-zA-Z0-9_./-]+")) return s;
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void recordExternalMember(TeamManager.Team team, String name, String paneId) {
        // For external backends, create a placeholder member
        var member = new TeamManager.Member(name, null, null);
        member.active = true;
        // Store paneId via field access (simple approach)
        synchronized (team) {
            team.members.put(name, member);
        }
    }
}
