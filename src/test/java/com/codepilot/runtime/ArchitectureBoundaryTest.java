package com.codepilot.runtime;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ArchitectureBoundaryTest {
    @Test void tuiDoesNotConstructCoreRuntimeImplementations() throws Exception {
        String source=Files.readString(Path.of("src/main/java/com/codepilot/tui/CodePilotModel.java"));
        assertFalse(source.contains("new Agent("));
        assertFalse(source.contains("new PermissionChecker("));
        assertFalse(source.contains("new HookEngine("));
        assertFalse(source.contains("new McpManager("));
        assertFalse(source.contains("new LegacyMemoryProvider("));
        assertFalse(source.contains("new FileSystemSkillProvider("));
        assertFalse(source.contains("ToolRegistry.createDefault("));
        assertFalse(source.contains("new com.codepilot.evolution."));
        assertFalse(source.contains("com.codepilot.runtime.plugin."));
        assertFalse(source.contains("RuntimeBootstrap"));
        assertFalse(source.contains("ConfigSnapshotLoader"));
        assertTrue(source.contains("ProfileRuntimeLauncher runtimeLauncher"));
        assertTrue(source.contains("ProfileApplicationRuntime profileRuntime"));
        assertFalse(source.contains("ProfileRuntime profileRuntime"));
    }

    @Test void tuiDoesNotImportCompositionOrPluginImplementationPackages() throws Exception {
        Path tuiRoot = Path.of("src/main/java/com/codepilot/tui");
        List<String> violations = new ArrayList<>();
        List<String> forbidden = List.of(
                "import com.codepilot.runtime.plugin.",
                "import com.codepilot.runtime.RuntimeBootstrap",
                "import com.codepilot.runtime.ConfigSnapshotLoader",
                "import com.codepilot.evolution.",
                "import com.codepilot.runtime.ProfileRuntime;"
        );
        try (var paths = Files.walk(tuiRoot)) {
            paths.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                try {
                    for (String line : Files.readAllLines(path)) {
                        for (String prefix : forbidden) {
                            if (line.startsWith(prefix)) {
                                violations.add(path + ": " + line);
                            }
                        }
                    }
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        }
        assertTrue(violations.isEmpty(), "TUI composition/plugin imports: " + violations);
    }

    @Test void productionCompositionRootIsTheOnlyBootstrapEntryPoint() throws Exception {
        List<String> violations = new ArrayList<>();
        try (var paths = Files.walk(Path.of("src/main/java/com/codepilot"))) {
            paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().endsWith("RuntimeBootstrap.java"))
                    .filter(path -> !path.toString().endsWith("CodePilot.java"))
                    .filter(path -> !path.toString().endsWith("HeadlessAgentRunner.java"))
                    .forEach(path -> {
                        try {
                            String source = Files.readString(path);
                            if (source.contains("RuntimeBootstrap.startProfile(")
                                    || source.contains("new RuntimeBootstrap(")) {
                                violations.add(path.toString());
                            }
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                    });
        }
        assertTrue(violations.isEmpty(), "non-root bootstrap usage: " + violations);
    }

    @Test void legacyCompatibilityPluginIsNotProductionCode() {
        assertFalse(Files.exists(Path.of("src/main/java/com/codepilot/runtime/plugin/builtin/LegacyComponentsPlugin.java")));
        assertFalse(doesProductionSourceContain("legacy-components"));
    }

    @Test void nonPresentationPackagesDoNotDependOnTui() throws Exception {
        List<String> violations = new ArrayList<>();
        try (var paths = Files.walk(Path.of("src/main/java/com/codepilot"))) {
            paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().contains("\\tui\\"))
                    .filter(path -> !path.getFileName().toString().equals("CodePilot.java"))
                    .forEach(path -> collectImport(path, "import com.codepilot.tui", violations));
        }
        assertTrue(violations.isEmpty(), "domain-to-TUI dependencies: " + violations);
    }

    @Test void builtinPluginsDoNotImportOtherPluginImplementations() throws Exception {
        Path root = Path.of("src/main/java/com/codepilot/runtime/plugin/builtin");
        List<String> violations = new ArrayList<>();
        try (var paths = Files.walk(root)) {
            paths.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                try {
                    String ownType = path.getFileName().toString().replace(".java", "");
                    for (String line : Files.readAllLines(path)) {
                        String prefix = "import com.codepilot.runtime.plugin.builtin.";
                        if (line.startsWith(prefix) && !line.contains("." + ownType + ";")) {
                            violations.add(path + ": " + line);
                        }
                    }
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        }
        assertTrue(violations.isEmpty(), "plugin implementation dependencies: " + violations);
    }

    @Test void serviceRegistryStaysInsideCompositionBoundaries() throws Exception {
        Path root = Path.of("src/main/java/com/codepilot");
        List<String> violations = new ArrayList<>();
        try (var paths = Files.walk(root)) {
            paths.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String normalized = path.toString().replace('\\', '/');
                boolean allowed = normalized.contains("/runtime/plugin/")
                        || normalized.endsWith("/runtime/RuntimeBootstrap.java")
                        || normalized.endsWith("/runtime/ProfileRuntime.java");
                if (!allowed) collectImport(path,
                        "import com.codepilot.runtime.plugin.ServiceRegistry", violations);
            });
        }
        assertTrue(violations.isEmpty(), "service-locator dependencies: " + violations);
    }

    private static void collectImport(Path path, String forbidden, List<String> violations) {
        try {
            for (String line : Files.readAllLines(path)) {
                if (line.startsWith(forbidden)) violations.add(path + ": " + line);
            }
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static boolean doesProductionSourceContain(String text) {
        try (var paths = Files.walk(Path.of("src/main/java"))) {
            return paths.filter(path -> path.toString().endsWith(".java")).anyMatch(path -> {
                try { return Files.readString(path).contains(text); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
            });
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
