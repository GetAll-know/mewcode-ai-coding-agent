package com.codepilot.session.event.projection;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RecoveryProjection {
    public record ActiveSkill(String name, String version, String body, List<String> allowedTools) { }
    public record State(String plan, Set<String> activeSkills, Map<String, ActiveSkill> activeSkillStates,
                        String compactionSummary, Map<String, String> subagents) { }

    private RecoveryProjection() { }

    public static State project(List<? extends SessionEvent> events) {
        String plan = "";
        String summary = "";
        Set<String> skills = new LinkedHashSet<>();
        Map<String, ActiveSkill> skillStates = new LinkedHashMap<>();
        Map<String, String> subagents = new LinkedHashMap<>();
        for (SessionEvent event : events) {
            switch (event.type()) {
                case EventTypes.PLAN_CHANGED -> plan = event.data().path("content").asText("");
                case EventTypes.SKILL_INVOKED -> {
                    String name = event.data().path("name").asText("");
                    skills.add(name);
                    var tools = new java.util.ArrayList<String>();
                    event.data().path("allowed_tools").forEach(value -> tools.add(value.asText()));
                    skillStates.put(name, new ActiveSkill(name,
                            event.data().path("version").asText(""),
                            event.data().path("body").asText(""), List.copyOf(tools)));
                }
                case EventTypes.COMPACTION_SUMMARY -> summary = event.data().path("summary").asText("");
                case EventTypes.SUBAGENT_CREATED, EventTypes.SUBAGENT_STATUS,
                     EventTypes.SUBAGENT_COMPLETED -> subagents.put(
                        event.data().path("subagent_id").asText(""),
                        event.data().path("status").asText(""));
                default -> { }
            }
        }
        skills.remove("");
        skillStates.remove("");
        subagents.remove("");
        return new State(plan, Set.copyOf(skills), Map.copyOf(skillStates),
                summary, Map.copyOf(subagents));
    }
}
