// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.teams;

import com.codepilot.agent.AgentEvent;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Main loop for in-process teammates.
 */
public final class TeammateRunner {

    public static final String LEAD_NAME = "lead";
    public static final String SHUTDOWN_PREFIX = "[shutdown]";

    public static final long IDLE_POLL_MS = 500;

    private TeammateRunner() {}

    /**
     * Runs a teammate agent loop in the current thread. Blocks until shutdown
     * or context cancellation (thread interrupt).
     */
    public static void runInProcessTeammate(
            TeamManager.Team team,
            TeamManager.Member member,
            String initialPrompt,
            String addendum
    ) {
        BlockingQueue<AgentEvent> eventOut = new LinkedBlockingQueue<>(32);

        // Create progress tracker and attach to member
        var progress = new TeammateProgress(member.getName(), team.getName(), "Working");
        member.progress = progress;

        if (addendum != null && !addendum.isEmpty()) {
            member.conv.addSystemReminder(addendum);
        }

        // Inject any pending mailbox messages
        injectPendingMessages(team, member.getName(), member.conv);

        // First turn: use initial prompt
        member.conv.addUserMessage(initialPrompt);

        // Run agent
        var agentQueue = member.agent.run(member.conv);
        String initialReport = drainAgentEvents(agentQueue, eventOut, progress);

        boolean stopAfterInitial = Boolean.parseBoolean(
                System.getProperty("codepilot.team.stopAfterInitialReport", "false"));
        if (stopAfterInitial) {
            // A teammate can exhaust its first bounded loop on inspection and
            // still emit a plausible report. Keep it active until it leaves a
            // real source/test change in the shared worktree.
            for (int retry = 0; retry < 2 && collectChangedPaths(member.agent.getWorkDir()).isBlank(); retry++) {
                member.conv.addUserMessage(
                        "Your report contains no actual shared-worktree source or test changes. "
                                + "Implement the smallest complete fix in your assigned files now, then report the changed paths. "
                                + "Do not perform more broad inspection or return a plan.");
                agentQueue = member.agent.run(member.conv);
                String retryReport = drainAgentEvents(agentQueue, eventOut, progress);
                if (!retryReport.isBlank()) {
                    initialReport = initialReport + "\nFollow-up implementation report:\n" + retryReport;
                }
            }
        }
        if (stopAfterInitial) {
            // Publish the terminal state before the report so the Lead's
            // mailbox drain can emit the all-teammates-complete gate.
            member.active = false;
            progress.setStatus("completed");
        }
        sendReport(team, member.getName(), member.agent.getWorkDir(), initialReport, "completed initial task");
        if (stopAfterInitial && team.allMembersCompleted()) {
            System.setProperty("codepilot.team.reportsReady", "true");
        }

        // Evaluation tasks use non-overlapping file ownership. Once the
        // bounded initial assignment is reported, keeping a teammate alive
        // only invites redundant follow-up turns and mailbox polling. The
        // interactive UI can retain the old behavior by disabling this flag.
        if (stopAfterInitial) {
            return;
        }

        // Subsequent turns: wait for mailbox messages
        while (!Thread.currentThread().isInterrupted()) {
            var result = waitForNextPromptOrShutdown(team, member.getName());
            if (result.shutdown || result.prompt == null) break;

            member.conv.addUserMessage(result.prompt);
            agentQueue = member.agent.run(member.conv);
            String followupReport = drainAgentEvents(agentQueue, eventOut, progress);

            sendReport(team, member.getName(), member.agent.getWorkDir(), followupReport, "completed follow-up");
        }

        member.active = false;
        progress.setStatus("completed");
    }

    /**
     * Drains lead's mailbox across all teams, returning formatted notification strings.
     * Called by the Lead's NotificationFn each iteration.
     */
    public static List<String> drainLeadMailbox(TeamManager teamMgr) {
        if (teamMgr == null) return List.of();
        var result = new java.util.ArrayList<String>();
        for (String teamName : teamMgr.listTeams()) {
            var team = teamMgr.getTeam(teamName);
            if (team == null) continue;
            var messages = team.getMailBox().readUnread(LEAD_NAME);
            if (messages.isEmpty()) continue;

            var sb = new StringBuilder();
            sb.append("<team-notification team=\"").append(teamName).append("\">\n");
            boolean allInactive = !team.memberNames().isEmpty()
                    && team.memberNames().stream()
                    .map(team::getMember)
                    .allMatch(member -> member != null && !member.isActive());
            if (allInactive) {
                sb.append("SYSTEM: all spawned teammates have delivered their initial reports. "
                        + "Stop sending messages or spawning teammates; integrate the reported edits in the shared worktree now, "
                        + "run the final focused tests, and finish the task.\n");
            }
            for (var msg : messages) {
                sb.append("from=").append(msg.from()).append(": ").append(msg.text()).append("\n");
            }
            sb.append("</team-notification>");
            result.add(sb.toString());

            team.getMailBox().markAllRead(LEAD_NAME);
        }
        return result;
    }

    /**
     * Builds the system reminder addendum for a teammate.
     */
    public static String buildTeammateAddendum(String teamName, String memberName, List<String> otherMembers) {
        var sb = new StringBuilder();
        sb.append("You are a member of team \"").append(teamName).append("\". ");
        sb.append("Your name is \"").append(memberName).append("\".\n\n");
        if (otherMembers != null && !otherMembers.isEmpty()) {
            sb.append("Other team members: ").append(String.join(", ", otherMembers)).append("\n\n");
        }
        sb.append("You can communicate with teammates using the SendMessage tool.\n");
        sb.append("Messages from teammates arrive as system reminders at the start of each turn.\n");
        sb.append("This is an implementation assignment, not a research-only assignment: before reporting completion, you must edit the assigned production or test files in the shared worktree. Do not send an inspection-only report unless the task is genuinely blocked; if blocked, state the exact missing dependency or failing command.\n");
        sb.append("When you finish your current task, simply stop calling tools — ");
        sb.append("an idle notification will be sent to the lead automatically.");
        return sb.toString();
    }

    /**
     * Injects unread mailbox messages as a system reminder.
     */
    public static void injectPendingMessages(
            TeamManager.Team team, String memberName,
            com.codepilot.conversation.ConversationManager conv
    ) {
        var messages = team.getMailBox().readUnread(memberName);
        if (messages.isEmpty()) return;

        var sb = new StringBuilder("You have new messages:\n\n");
        for (var msg : messages) {
            sb.append("From ").append(msg.from()).append(": ").append(msg.text()).append("\n\n");
        }
        conv.addSystemReminder(sb.toString());
        team.getMailBox().markAllRead(memberName);
    }

    public static boolean isShutdownRequest(String message) {
        return message != null && message.strip().startsWith(SHUTDOWN_PREFIX);
    }

    public static String createIdleNotification(String memberName, String reason) {
        return "[idle] %s: %s (at %s)".formatted(memberName, reason,
                java.time.Instant.now().toString());
    }

    // ── Internal helpers ──────────────────────────────────────────────

    private record WaitResult(String prompt, boolean shutdown) {}

    private static WaitResult waitForNextPromptOrShutdown(TeamManager.Team team, String memberName) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(IDLE_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new WaitResult(null, true);
            }

            var messages = team.getMailBox().readUnread(memberName);
            if (messages.isEmpty()) continue;

            for (var msg : messages) {
                if (isShutdownRequest(msg.text())) {
                    team.getMailBox().markAllRead(memberName);
                    return new WaitResult(null, true);
                }
            }

            // Format as prompt
            var sb = new StringBuilder("You have new messages from your team:\n\n");
            for (var msg : messages) {
                sb.append("From ").append(msg.from()).append(": ").append(msg.text()).append("\n\n");
            }
            team.getMailBox().markAllRead(memberName);
            return new WaitResult(sb.toString(), false);
        }
        return new WaitResult(null, true);
    }

    private static String drainAgentEvents(BlockingQueue<AgentEvent> source, BlockingQueue<AgentEvent> sink,
                                            TeammateProgress progress) {
        StringBuilder report = new StringBuilder();
        while (true) {
            AgentEvent event;
            try {
                event = source.poll(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                progress.setStatus("failed");
                return report.toString();
            }
            if (event == null) return report.toString();
            sink.offer(event);

            // Record progress from agent events
            if (event instanceof AgentEvent.ToolUseEvent tue) {
                progress.recordToolUse(tue.toolName(), tue.args());
            } else if (event instanceof AgentEvent.UsageEvent ue) {
                progress.recordTokens(ue.inputTokens(), ue.outputTokens());
            } else if (event instanceof AgentEvent.ErrorEvent) {
                progress.setStatus("failed");
                return report.toString();
            } else if (event instanceof AgentEvent.StreamText text) {
                if (report.length() < 6000) report.append(text.text());
            } else if (event instanceof AgentEvent.LoopComplete) {
                return report.toString();
            }
        }
    }

    private static void sendReport(TeamManager.Team team, String memberName,
                                   String workDir, String report, String reason) {
        String body = report == null ? "" : report.strip();
        if (body.length() > 5000) body = body.substring(0, 5000) + "\n[report truncated]";
        String changedPaths = collectChangedPaths(workDir);
        String message = createIdleNotification(memberName, reason)
                + "\nActual shared-worktree paths at report time:\n"
                + (changedPaths.isBlank() ? "(none detected)" : changedPaths)
                + (body.isBlank() ? "" : "\nReport:\n" + body);
        team.sendMessage(memberName, LEAD_NAME, message);
    }

    private static String collectChangedPaths(String workDir) {
        if (workDir == null || workDir.isBlank()) return "";
        try {
            Process process = new ProcessBuilder("git", "-C", workDir, "status", "--short")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "(git status timed out)";
            }
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .strip();
            if (process.exitValue() != 0) return "(git status failed)";
            return output;
        } catch (Exception e) {
            return "(git status unavailable)";
        }
    }
}
