// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com


package com.codepilot.skill;

import com.codepilot.tool.ToolRegistry;

import java.util.function.Predicate;
import java.util.List;

/**
 * Slice of Agent state that the executor needs to drive inline-mode skills.
 * Declared as an interface so the skills package doesn't import the agent
 * package (avoids circular dependency).
 */
public interface SkillHost {

    void activateSkill(String name, String body);

    void setToolFilter(Predicate<String> filter);

    ToolRegistry toolRegistry();

    default boolean isToolAllowed(String name) { return toolRegistry().get(name) != null; }

    /**
     * Record that this skill ran, so its SOP body can be re-attached after
     * a Layer 2 compaction wipes the transcript. Default no-op for hosts
     * that don't track recovery state.
     */
    default void recordSkillInvocation(String name, String body) {}

    default void recordSkillInvocation(Invocation invocation, String body) {
        recordSkillInvocation(invocation.name(), body);
    }

    record Invocation(String name, String version, String mode,
                      String source, List<String> allowedTools) {
        public Invocation {
            version = version == null ? "" : version;
            mode = mode == null ? "inline" : mode;
            source = source == null ? "" : source;
            allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools);
        }
    }
}
