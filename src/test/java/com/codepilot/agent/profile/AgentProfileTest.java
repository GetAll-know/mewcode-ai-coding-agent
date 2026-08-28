package com.codepilot.agent.profile;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AgentProfileTest {
    @Test
    void builtInPlanAndReviewProfilesAreReadOnlyAndChildCannotExpandParent() {
        assertTrue(AgentProfiles.PLAN.deniedTools().contains("WriteFile"));
        assertTrue(AgentProfiles.REVIEW.deniedTools().contains("EditFile"));
        assertTrue(AgentProfiles.list().stream().allMatch(profile -> profile.plugins().isEmpty()));

        var child = new AgentProfile("child", AgentProfiles.CODING.permissionMode(),
                Set.of("ReadFile", "WriteFile"), Set.of(), List.of(), "", 0);
        var narrowed = AgentProfiles.SAFE.narrowWith(child);
        assertEquals(Set.of("ReadFile"), narrowed.allowedTools());
    }

    @Test
    void strictParserRejectsUnknownFieldsPluginsProvidersAndWrongTypes() {
        assertThrows(IllegalArgumentException.class, () -> AgentProfileParser.parse(
                Map.of("id", "x", "surprise", true), Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> AgentProfileParser.parse(
                Map.of("id", "x", "plugins", List.of("missing")), Set.of("known"), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> AgentProfileParser.parse(
                Map.of("id", "x", "provider", "missing"), Set.of(), Set.of("main")));
        assertThrows(IllegalArgumentException.class, () -> AgentProfileParser.parse(
                Map.of("id", "x", "allowed_tools", "ReadFile"), Set.of(), Set.of()));
    }
}
