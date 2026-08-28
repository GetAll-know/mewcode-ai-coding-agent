package com.codepilot.evolution.install;

import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.skill.provider.FileSystemSkillProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.codepilot.evolution.version.SkillVersionStoreTest.artifact;
import static org.junit.jupiter.api.Assertions.*;

class SkillInstallationPluginTest {
    @TempDir Path tempDir;

    @Test
    void activeVersionMaterializesWithoutPrivateRuntimeDataAndReloads() throws Exception {
        Path project = tempDir.resolve("project");
        var store = new SkillVersionStore(tempDir.resolve("evolution"));
        var version = store.saveBaby(artifact("---\nname: inspect-config\ndescription: inspect safely\n---\nRead it."));
        store.writeManifest(new SkillLifecycleManifest("inspect-config", version.id(), null,
                List.of(), null, false, List.of("atom-a")));
        var installer = new SkillInstallationPlugin(store, project.resolve(".codepilot/skills"));
        assertTrue(installer.installActive("inspect-config"));
        Path installed = project.resolve(".codepilot/skills/inspect-config");
        assertTrue(Files.isRegularFile(installed.resolve("SKILL.md")));
        assertFalse(Files.exists(installed.resolve("artifact.json")));
        assertTrue(new FileSystemSkillProvider(project.toString()).load("inspect-config").isPresent());
    }

    @Test
    void failedReplacementRestoresPreviousInstalledVersion() throws Exception {
        Path installedRoot = tempDir.resolve("installed");
        Path current = installedRoot.resolve("inspect-config");
        Files.createDirectories(current);
        Files.writeString(current.resolve("SKILL.md"), "old version");
        var store = new SkillVersionStore(tempDir.resolve("evolution"));
        var version = store.saveBaby(artifact("new version"));
        AtomicInteger moves = new AtomicInteger();
        var installer = new SkillInstallationPlugin(store, installedRoot, (from, to) -> {
            if (moves.incrementAndGet() == 2) throw new IOException("simulated Windows file occupation");
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        });
        assertThrows(IllegalStateException.class, () -> installer.install("inspect-config", version.id()));
        assertEquals("old version", Files.readString(current.resolve("SKILL.md")));
    }

    @Test
    void unicodeAndSpaceContainingWindowsStyleProjectPathIsSupported() throws Exception {
        Path project = tempDir.resolve("中文 项目");
        var store = new SkillVersionStore(project.resolve(".codepilot/skill-evolution/skills"));
        var version = store.saveBaby(artifact("---\nname: inspect-config\ndescription: inspect safely\n---\n中文路径"));
        store.writeManifest(new SkillLifecycleManifest("inspect-config", version.id(), null,
                List.of(), null, false, List.of("atom-a")));
        var installer = new SkillInstallationPlugin(store, project.resolve(".codepilot/skills"));
        assertTrue(installer.installActive("inspect-config"));
        assertTrue(Files.readString(project.resolve(".codepilot/skills/inspect-config/SKILL.md")).contains("中文路径"));
    }

    @Test
    void tamperedOrUndeclaredVersionFilesAreRejectedBeforeInstallation() throws Exception {
        var store = new SkillVersionStore(tempDir.resolve("verified-versions"));
        var version = store.saveBaby(artifact("trusted"));
        var installer = new SkillInstallationPlugin(store, tempDir.resolve("verified-installed"));
        Files.writeString(version.directory().resolve("SKILL.md"), "tampered");
        assertThrows(IllegalStateException.class,
                () -> installer.install("inspect-config", version.id()));
        assertFalse(Files.exists(tempDir.resolve("verified-installed/inspect-config")));

        var clean = store.saveBaby(artifact("second trusted"));
        Files.writeString(clean.directory().resolve("undeclared.txt"), "unexpected");
        assertThrows(IllegalStateException.class,
                () -> installer.install("inspect-config", clean.id()));
        assertFalse(Files.exists(tempDir.resolve("verified-installed/inspect-config")));
    }

    @Test
    void installationPublishesStartedAndSucceededMetrics() throws Exception {
        var store = new SkillVersionStore(tempDir.resolve("metric-versions"));
        var version = store.saveBaby(artifact("metric version"));
        var installer = new SkillInstallationPlugin(store, tempDir.resolve("metric-installed"));
        var bus = new com.codepilot.runtime.plugin.RuntimeEventBus();
        var emitted = new java.util.concurrent.CopyOnWriteArrayList<com.codepilot.telemetry.EvolutionRuntimeEvent>();
        bus.subscribe(com.codepilot.telemetry.EvolutionRuntimeEvent.class, emitted::add);
        var manager = new com.codepilot.runtime.plugin.PluginManager(
                new com.codepilot.runtime.plugin.ServiceRegistry(), bus,
                com.codepilot.runtime.plugin.ServiceScope.global("install-metric"));
        try {
            manager.mountAll(List.of(installer));
            installer.install("inspect-config", version.id());
        } finally {
            manager.close();
        }
        assertTrue(emitted.stream().anyMatch(event -> "installation".equals(event.phase())
                && "started".equals(event.status())));
        assertTrue(emitted.stream().anyMatch(event -> "installation".equals(event.phase())
                && "succeeded".equals(event.status())));
    }
}
