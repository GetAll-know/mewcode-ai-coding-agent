// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.skill;

import com.codepilot.evolution.activation.OutcomeRecorder;

import com.codepilot.conversation.Message;
import com.codepilot.skill.SkillCatalog.Skill;
import com.codepilot.skill.SkillCatalog.SkillMeta;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.skill.provider.SkillDescriptor;

import java.util.*;

/**
 * Executes skills in inline or fork mode.
 */
public final class SkillExecutor {

    private static final int FORK_RECENT_COUNT = 5;

    private SkillExecutor() {}

    /**
     * Activates the skill's SOP on the host agent, applies the
     * allowed_tools whitelist, and returns the rendered prompt body.
     */
    public static String executeInline(Skill skill, String args, SkillHost host) {
        return executeInline(skill, args, host, null);
    }

    public static String executeInline(Skill skill, String args, SkillHost host,
                                       SkillDescriptor descriptor) {
        return executeInline(skill, args, host, descriptor, null);
    }

    public static String executeInline(Skill skill, String args, SkillHost host,
                                       SkillDescriptor descriptor, OutcomeRecorder outcomes) {
        long started = System.currentTimeMillis();
        assertAllowedToolsExist(skill, host);
        try {
            String body = substituteArguments(skill.promptBody(), args);
            host.activateSkill(skill.meta().name(), body);
            host.recordSkillInvocation(invocation(skill, descriptor), body);

            if (skill.meta().allowedTools() != null && !skill.meta().allowedTools().isEmpty()) {
                Set<String> allowed = new HashSet<>(skill.meta().allowedTools());
                host.setToolFilter(allowed::contains);
            } else {
                host.setToolFilter(null);
            }
            record(outcomes, skill, descriptor, true, "", started);
            return body;
        } catch (RuntimeException failure) {
            record(outcomes, skill, descriptor, false, failure.getClass().getSimpleName(), started);
            throw failure;
        }
    }

    /**
     * Executes the skill in an isolated sub-agent and returns the
     * final assistant text.
     */
    public static String executeFork(Skill skill, String args, SkillForkHost host) {
        return executeFork(skill, args, host, null);
    }

    public static String executeFork(Skill skill, String args, SkillForkHost host,
                                     SkillDescriptor descriptor) {
        return executeFork(skill, args, host, descriptor, null);
    }

    public static String executeFork(Skill skill, String args, SkillForkHost host,
                                     SkillDescriptor descriptor, OutcomeRecorder outcomes) {
        long started = System.currentTimeMillis();
        assertAllowedToolsExist(skill, host);
        try {
            String body = substituteArguments(skill.promptBody(), args);
            host.recordSkillInvocation(invocation(skill, descriptor), body);
            List<Message> seed = buildForkSeed(skill.meta().forkContext(), host.snapshotParentMessages());
            String result = host.runSubAgent(body, seed, skill.meta().allowedTools(), skill.meta().model());
            record(outcomes, skill, descriptor, true, "", started);
            return result;
        } catch (RuntimeException failure) {
            record(outcomes, skill, descriptor, false, failure.getClass().getSimpleName(), started);
            throw failure;
        }
    }

    private static void record(OutcomeRecorder outcomes, Skill skill, SkillDescriptor descriptor,
                               boolean success, String failureClass, long started) {
        if (outcomes == null) return;
        String version = descriptor == null ? "unversioned" : descriptor.version().value();
        String route = descriptor == null || descriptor.source().isBlank()
                ? skill.meta().mode() : descriptor.source();
        outcomes.record(new OutcomeRecorder.Outcome(outcomes.sessionId(), skill.meta().name(), version,
                route, success, failureClass, Math.max(0, System.currentTimeMillis() - started)));
    }

    private static SkillHost.Invocation invocation(Skill skill, SkillDescriptor descriptor) {
        return new SkillHost.Invocation(skill.meta().name(),
                descriptor == null ? "" : descriptor.version().value(),
                skill.meta().mode(), descriptor == null ? "" : descriptor.source(),
                skill.meta().allowedTools());
    }

    static String substituteArguments(String body, String args) {
        if (args == null || args.isBlank()) {
            return body;
        }
        if (body.contains("$ARGUMENTS")) {
            return body.replace("$ARGUMENTS", args);
        }
        return body + "\n\n## User Request\n\n" + args;
    }

    static List<Message> buildForkSeed(String mode, List<Message> parent) {
        if (parent == null || parent.isEmpty()) {
            return List.of();
        }
        return switch (mode != null ? mode : "none") {
            case "full" -> new ArrayList<>(parent);
            case "recent" -> {
                if (parent.size() <= FORK_RECENT_COUNT) {
                    yield new ArrayList<>(parent);
                }
                yield new ArrayList<>(parent.subList(parent.size() - FORK_RECENT_COUNT, parent.size()));
            }
            default -> List.of();
        };
    }

    private static void assertAllowedToolsExist(Skill skill, SkillHost host) {
        List<String> allowed = skill.meta().allowedTools();
        if (allowed == null || allowed.isEmpty()) {
            return;
        }
        for (String name : allowed) {
            if (!host.isToolAllowed(name)) {
                throw new IllegalStateException(
                        "Skill '" + skill.meta().name() + "' declares allowed tool '"
                                + name + "' which is not available in the active profile");
            }
        }
    }
}
