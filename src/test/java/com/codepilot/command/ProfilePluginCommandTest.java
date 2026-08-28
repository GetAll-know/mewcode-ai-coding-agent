package com.codepilot.command;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfilePluginCommandTest {
    @Test
    void profileAndPluginsAreVisibleReadOnlyCommands() {
        var registry = new CommandRegistry();
        assertTrue(registry.find("profile").isPresent());
        assertTrue(registry.find("plugins").isPresent());
        assertTrue(registry.listVisible().stream().anyMatch(command -> command.name().equals("profile")));
        assertTrue(registry.listVisible().stream().anyMatch(command -> command.name().equals("plugins")));
    }

    @Test
    void duplicateCommandNamesAndAliasesAreRejected() {
        var registry = new CommandRegistry();
        assertThrows(IllegalStateException.class, () -> registry.register(
                new Command("plugins", "duplicate", new String[]{}, Command.CommandType.LOCAL, false),
                context -> "duplicate"));
        assertThrows(IllegalStateException.class, () -> registry.register(
                new Command("another", "alias collision", new String[]{"help"},
                        Command.CommandType.LOCAL, false), context -> "duplicate"));
    }

    @Test
    void formatterPreservesLegacyFieldsAndAddsDynamicDiagnostics() {
        var legacy = new com.codepilot.runtime.ApplicationRuntime.PluginView(
                "legacy", "1.0.0", "ACTIVE", List.of("base"), "failed");
        assertEquals("Runtime plugins:\n  legacy@1.0.0 state=ACTIVE requires=[base] error=failed\n",
                PluginStatusFormatter.format(List.of(legacy)));

        var dynamic = new com.codepilot.runtime.ApplicationRuntime.PluginView(
                "dynamic", "2.0.0", "WAITING", List.of(), "missing-capability:clock",
                "HOST_INSTANCE", List.of("example.Clock@2.0.0"),
                List.of("example.Clock>=2.0.0[REQUIRED]"),
                List.of("example.Clock=MISSING"), 2, 1, 1234);
        String output = PluginStatusFormatter.format(List.of(dynamic));
        assertTrue(output.contains("dynamic@2.0.0 state=WAITING"));
        assertTrue(output.contains("reason=missing-capability:clock"));
        assertTrue(output.contains("source=HOST_INSTANCE"));
        assertTrue(output.contains("offers=[example.Clock@2.0.0]"));
        assertTrue(output.contains("needs=[example.Clock>=2.0.0[REQUIRED]]"));
        assertTrue(output.contains("bindings=[example.Clock=MISSING]"));
        assertTrue(output.contains("inFlight=2 retries=1 nextRetryAt=1234"));
    }
}
