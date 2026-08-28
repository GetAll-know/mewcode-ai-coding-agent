package com.codepilot.prompt.assembly;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PromptAssemblyTest {
    @Test
    void assemblesStableOrderedBudgetedSystemAndContextSections() {
        var assembly = new PromptAssembly("base");
        assembly.register(ContextContributor.fixed("later", 20, true,
                new PromptSection("context.later", 20, 3,
                        PromptSection.Target.CONTEXT, "abcdef")));
        assembly.register(ContextContributor.fixed("earlier", 10, true,
                new PromptSection("system.earlier", 10, 100,
                        PromptSection.Target.SYSTEM, "policy")));

        var result = assembly.assemble(new ContextContributor.Context(".", 1, Map.of()));

        assertEquals("base\n\npolicy", result.systemPrompt());
        assertEquals("context.later", result.contextSections().getFirst().id());
        assertTrue(result.contextSections().getFirst().content().startsWith("abc"));
        assertTrue(result.contextSections().getFirst().content().contains("section truncated"));
    }

    @Test
    void requiredFailureStopsAndOptionalFailureIsObservableWithoutPromptContent() {
        var optional = new PromptAssembly("base");
        optional.register(failing("memory.recall", false));
        var result = optional.assemble(new ContextContributor.Context(".", 1, Map.of()));
        assertEquals(1, result.optionalFailures().size());
        assertEquals("memory.recall", result.optionalFailures().getFirst().contributorId());

        var required = new PromptAssembly("base");
        required.register(failing("project.instructions", true));
        assertThrows(PromptAssemblyException.class,
                () -> required.assemble(new ContextContributor.Context(".", 1, Map.of())));
    }

    @Test
    void registrationRemovalAndDuplicateSectionIdsAreFailLoud() throws Exception {
        var assembly = new PromptAssembly("base");
        var registration = assembly.register(ContextContributor.fixed("one", 1, true,
                new PromptSection("same", 1, 10, PromptSection.Target.CONTEXT, "one")));
        assembly.register(ContextContributor.fixed("two", 2, true,
                new PromptSection("same", 2, 10, PromptSection.Target.CONTEXT, "two")));
        assertThrows(IllegalStateException.class,
                () -> assembly.assemble(new ContextContributor.Context(".", 1, Map.of())));
        registration.close();
        assertEquals(List.of("two"), assembly.assemble(
                new ContextContributor.Context(".", 1, Map.of())).contextSections()
                .stream().map(PromptSection::content).toList());
    }

    private static ContextContributor failing(String id, boolean required) {
        return new ContextContributor() {
            public String id() { return id; }
            public int order() { return 1; }
            public boolean required() { return required; }
            public List<PromptSection> contribute(Context context) {
                throw new IllegalStateException("unavailable");
            }
        };
    }
}
