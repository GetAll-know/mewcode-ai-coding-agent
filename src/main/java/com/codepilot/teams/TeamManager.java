// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.teams;

import com.codepilot.agent.Agent;
import com.codepilot.agent.AgentEvent;
import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.tool.ToolRegistry;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;

/**
 * Manages multi-agent teams with mailbox-based communication.
 */
public class TeamManager {

    public enum TeamMode { IN_PROCESS, TMUX }

    private final Map<String, Team> teams = new LinkedHashMap<>();

    public synchronized Team createTeam(String name, TeamMode mode) {
        Team team = new Team(name, mode);
        teams.put(name, team);
        return team;
    }

    /** Maximum in-process teammates for evaluation runs; prevents coordination fan-out. */
    public int maxMembers() {
        return Math.max(1, Integer.getInteger("codepilot.team.maxMembers", 2));
    }

    public synchronized Team getTeam(String name) {
        return teams.get(name);
    }

    public synchronized void deleteTeam(String name) {
        Team team = teams.remove(name);
        if (team != null) {
            team.stopAll();
        }
    }

    public synchronized List<String> listTeams() {
        return new ArrayList<>(teams.keySet());
    }

    public synchronized void closeAll() {
        for (Team team : teams.values()) {
            team.stopAll();
        }
        teams.clear();
    }

    public synchronized List<TeammateProgress> getAllTeammateProgress() {
        return teams.values().stream()
                .flatMap(t -> t.getTeammateProgressList().stream())
                .toList();
    }

    /** True while an evaluation Team still has a teammate that has not published its report. */
    public synchronized boolean hasIncompleteTeams() {
        return teams.values().stream().anyMatch(team -> !team.allMembersCompleted());
    }

    public static TeamMode detectBackend() {
        return TeamMode.IN_PROCESS;
    }

    public static TeamMode detectPaneBackend() {
        if (System.getenv("TMUX") != null && !System.getenv("TMUX").isEmpty()) {
            return TeamMode.TMUX;
        }
        try {
            Process p = new ProcessBuilder("which", "tmux").start();
            if (p.waitFor() == 0) return TeamMode.TMUX;
        } catch (Exception ignored) {}
        return TeamMode.IN_PROCESS;
    }

    // ── Inner classes ──────────────────────────────────────────────────

    private static Path teamsBaseDir() {
        return Path.of(System.getProperty("user.dir"), ".codepilot", "teams");
    }

    public static class Team {
        final String name;
        final TeamMode mode;
        final Map<String, Member> members = new LinkedHashMap<>();
        private final FileMailBox mailBox;

        public Team(String name, TeamMode mode) {
            this.name = name;
            this.mode = mode;
            this.mailBox = new FileMailBox(teamsBaseDir().resolve(name).resolve("inboxes"));
        }

        public String getName() { return name; }
        public TeamMode getMode() { return mode; }

        public FileMailBox getMailBox() { return mailBox; }

        public synchronized Member addMember(String name, LlmClient client, ToolRegistry registry,
                                             String protocol, ProviderConfig cfg) {
            int max = Math.max(1, Integer.getInteger("codepilot.team.maxMembers", 2));
            if (members.size() >= max) {
                throw new IllegalStateException("team member limit reached: " + max);
            }
            Agent ag = new Agent(client, registry, protocol, cfg);
            Member member = new Member(name, ag, new ConversationManager());
            members.put(name, member);
            return member;
        }

        public synchronized BlockingQueue<AgentEvent> startMember(String name, String task) {
            Member member = members.get(name);
            if (member == null) return null;
            member.conv.addUserMessage(task);
            BlockingQueue<AgentEvent> queue = member.agent.run(member.conv);
            member.active = true;
            return queue;
        }

        public synchronized void stopMember(String name) {
            Member member = members.get(name);
            if (member != null) {
                member.active = false;
                member.agent.cancel();
                if (member.thread != null) {
                    member.thread.interrupt();
                }
            }
        }

        public synchronized void stopAll() {
            for (Member m : members.values()) {
                m.active = false;
                m.agent.cancel();
                if (m.thread != null) m.thread.interrupt();
            }
        }

        public synchronized Member getMember(String name) {
            return members.get(name);
        }

        public synchronized boolean hasMember(String name) {
            return members.containsKey(name);
        }

        public synchronized List<String> memberNames() {
            return new ArrayList<>(members.keySet());
        }

        /** Returns true once every spawned member has published its terminal report. */
        public synchronized boolean allMembersCompleted() {
            return !members.isEmpty() && members.values().stream().allMatch(member -> !member.active);
        }

        public void sendMessage(String from, String to, String content) {
            mailBox.send(to, new FileMailBox.MailMessage(from, content));
        }

        public List<TeammateProgress> getTeammateProgressList() {
            return members.values().stream()
                    .filter(m -> m.progress != null)
                    .map(m -> m.progress)
                    .toList();
        }
    }

    public static class Member {
        public final String name;
        public final Agent agent;
        public final ConversationManager conv;
        public volatile boolean active;
        public volatile Thread thread;
        public TeammateProgress progress;

        public Member(String name, Agent agent, ConversationManager conv) {
            this.name = name;
            this.agent = agent;
            this.conv = conv;
        }

        public String getName() { return name; }
        public boolean isActive() { return active; }
    }

}
