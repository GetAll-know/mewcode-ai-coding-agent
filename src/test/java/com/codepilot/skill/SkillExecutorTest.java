package com.codepilot.skill;

import com.codepilot.conversation.Message;
import com.codepilot.skill.SkillCatalog.Skill;
import com.codepilot.skill.SkillCatalog.SkillMeta;
import com.codepilot.skill.provider.SkillDescriptor;
import com.codepilot.skill.provider.SkillVersionRef;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class SkillExecutorTest {
    @Test
    void inlineUsesArgumentsActivatesContextPinsMetadataAndFiltersExecution() {
        var host = new Host();
        host.registry.register(tool("ReadFile"));
        Skill skill = skill("demo", "inline", "Inspect $ARGUMENTS", List.of("ReadFile"), "none");
        SkillDescriptor descriptor = descriptor(skill, "a".repeat(64));

        String rendered = SkillExecutor.executeInline(skill, "src", host, descriptor);

        assertEquals("Inspect src", rendered);
        assertEquals("Inspect src", host.activeBody);
        assertTrue(host.filter.test("ReadFile"));
        assertFalse(host.filter.test("WriteFile"));
        assertEquals(descriptor.version().value(), host.invocation.version());
    }

    @Test
    void unknownOrProfileDeniedAllowedToolFailsBeforeActivation() {
        var host = new Host();
        host.registry.register(tool("WriteFile"));
        Skill skill = skill("unsafe", "inline", "write", List.of("WriteFile"), "none");
        host.profileAllows = false;
        assertThrows(IllegalStateException.class,
                () -> SkillExecutor.executeInline(skill, "", host));
        assertNull(host.activeBody);
    }

    @Test
    void forkSubstitutesArgumentsAndHonorsRecentContext() {
        var host = new ForkHost();
        host.registry.register(tool("ReadFile"));
        for (int i = 0; i < 8; i++) host.parent.add(new Message("user", "m" + i));
        Skill skill = skill("forker", "fork", "Do $ARGUMENTS", List.of("ReadFile"), "recent");

        String output = SkillExecutor.executeFork(skill, "review", host);

        assertEquals("launched", output);
        assertEquals("Do review", host.body);
        assertEquals(5, host.seed.size());
        assertEquals("m3", host.seed.getFirst().getContent());
    }

    private static Skill skill(String name, String mode, String body,
                               List<String> tools, String forkContext) {
        return new Skill(new SkillMeta(name, "test", "", List.of(), tools,
                mode, "", forkContext), body, null, true);
    }

    private static SkillDescriptor descriptor(Skill skill, String version) {
        return new SkillDescriptor(skill.meta().name(), "test", skill.meta().mode(),
                skill.meta().allowedTools(), "project", new SkillVersionRef(version));
    }

    private static Tool tool(String name) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("ok"); }
        };
    }

    private static class Host implements SkillHost {
        final ToolRegistry registry = new ToolRegistry();
        String activeBody;
        Predicate<String> filter;
        Invocation invocation;
        boolean profileAllows = true;
        public void activateSkill(String name, String body) { activeBody = body; }
        public void setToolFilter(Predicate<String> value) { filter = value; }
        public ToolRegistry toolRegistry() { return registry; }
        public boolean isToolAllowed(String name) { return profileAllows && registry.get(name) != null; }
        public void recordSkillInvocation(Invocation value, String body) { invocation = value; }
    }

    private static final class ForkHost extends Host implements SkillForkHost {
        final List<Message> parent = new ArrayList<>();
        String body;
        List<Message> seed;
        public String runSubAgent(String value, List<Message> inherited,
                                  List<String> allowedTools, String model) {
            body = value;
            seed = inherited;
            return "launched";
        }
        public List<Message> snapshotParentMessages() { return parent; }
    }
}
