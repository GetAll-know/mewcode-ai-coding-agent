package com.codepilot.skill.provider;

import com.codepilot.skill.SkillCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FileSystemSkillProviderTest {
    @TempDir Path tempDir;

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void projectOverridesUserAndBuiltinWhileBodiesHotReloadWithNewVersion() throws Exception {
        String originalHome = System.getProperty("user.home");
        Path home = tempDir.resolve("home");
        Path project = tempDir.resolve("project");
        try {
            System.setProperty("user.home", home.toString());
            writeSkill(home.resolve(".codepilot/skills/demo"), "demo", "user");
            Path projectSkill = project.resolve(".codepilot/skills/demo");
            writeSkill(projectSkill, "demo", "project-v1");
            var meta = new SkillCatalog.SkillMeta("demo", "builtin", "", List.of(),
                    List.of(), "inline", "", "none");
            var builtin = new SkillCatalog.Skill(meta, "builtin", null, true);
            var provider = new FileSystemSkillProvider(project.toString(), List.of(builtin));

            assertEquals("project-v1", provider.load("demo").orElseThrow().promptBody());
            assertEquals("project", provider.source("demo"));
            String firstVersion = provider.list().getFirst().version().value();

            writeSkill(projectSkill, "demo", "project-v2");
            assertEquals("project-v2", provider.load("demo").orElseThrow().promptBody());
            assertNotEquals(firstVersion, provider.list().getFirst().version().value());
        } finally {
            if (originalHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", originalHome);
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void malformedSkillIsIsolatedAndReportedWithoutHidingValidSibling() throws Exception {
        String originalHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", tempDir.resolve("empty-home").toString());
            Path project = tempDir.resolve("project");
            writeSkill(project.resolve(".codepilot/skills/good"), "good", "valid");
            Path bad = project.resolve(".codepilot/skills/bad");
            Files.createDirectories(bad);
            Files.writeString(bad.resolve("SKILL.md"), "---\nname: bad\nunknown: value\n---\nbad");
            var provider = new FileSystemSkillProvider(project.toString());

            assertTrue(provider.load("good").isPresent());
            assertTrue(provider.load("bad").isEmpty());
            assertFalse(provider.errors().isEmpty());
        } finally {
            if (originalHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", originalHome);
        }
    }

    private static void writeSkill(Path dir, String name, String body) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), "---\nname: " + name
                + "\ndescription: test\nmode: inline\n---\n" + body);
    }
}
