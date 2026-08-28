package com.codepilot.evolution.install;

import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.CapabilityKey;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.CapabilityOffer;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.Registration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;

/** Materializes only the selected immutable version into the runtime skill directory. */
public final class SkillInstallationPlugin implements CodePilotPlugin,
        com.codepilot.runtime.spi.SkillInstallationService {
    private SkillVersionStore store;
    private Path installedRoot;
    private MoveOperation mover = SkillInstallationPlugin::defaultMove;
    private com.codepilot.runtime.plugin.RuntimeEventBus events;

    @FunctionalInterface interface MoveOperation { void move(Path from, Path to) throws Exception; }

    public SkillInstallationPlugin() { }
    public SkillInstallationPlugin(SkillVersionStore store, Path installedRoot) {
        this.store = store; this.installedRoot = installedRoot.toAbsolutePath().normalize();
    }
    SkillInstallationPlugin(SkillVersionStore store, Path installedRoot, MoveOperation mover) {
        this(store, installedRoot); this.mover = mover;
    }

    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("skill-installation", "1.0.0", java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of(com.codepilot.runtime.plugin.ScopeType.GLOBAL,
                        com.codepilot.runtime.plugin.ScopeType.PROFILE), SkillInstallationConfig.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(java.util.Set.of(new CapabilityOffer(
                        CapabilityKey.of(com.codepilot.runtime.spi.SkillInstallationService.class),
                        "1.0.0", true)), java.util.Set.of()));
    }

    @Override public Registration mount(PluginContext context) {
        events = context.events();
        if (store == null) {
            SkillInstallationConfig config = context.config(SkillInstallationConfig.class).orElseThrow();
            store = new SkillVersionStore(config.evolutionRoot()); installedRoot = config.installedSkillsRoot();
        }
        context.registerSingleton(SkillInstallationPlugin.class, this);
        return context.registerSingleton(
                com.codepilot.runtime.spi.SkillInstallationService.class, this);
    }

    public synchronized boolean installActive(String skillName) throws Exception {
        SkillLifecycleManifest manifest = store.manifest(skillName);
        if (manifest.disabled()) return false;
        String version = manifest.pinned() != null ? manifest.pinned() : manifest.main();
        if (version == null) return false;
        install(skillName, version);
        return true;
    }

    public synchronized void install(String skillName, String versionId) throws Exception {
        publish(skillName, versionId, "started");
        try {
        Path source = store.versionDirectory(skillName, versionId);
        if (!Files.isDirectory(source)) throw new IllegalArgumentException("missing skill version: " + versionId);
        store.verifyVersion(skillName, versionId);
        Files.createDirectories(installedRoot);
        Path target = safeTarget(skillName);
        Path temp = installedRoot.resolve("." + skillName + ".install-" + java.util.UUID.randomUUID());
        Path backup = installedRoot.resolve("." + skillName + ".backup-" + java.util.UUID.randomUUID());
        copyPublicArtifact(source, temp);
        boolean movedOld = false;
        try {
            if (Files.exists(target)) { mover.move(target, backup); movedOld = true; }
            mover.move(temp, target);
            if (movedOld) deleteTree(backup);
        } catch (Exception failure) {
            if (movedOld && !Files.exists(target) && Files.exists(backup)) {
                try { defaultMove(backup, target); } catch (Exception restore) { failure.addSuppressed(restore); }
            }
            if (Files.exists(temp)) try { deleteTree(temp); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw new IllegalStateException("skill install failed; prior active version was preserved when possible", failure);
        }
        publish(skillName, versionId, "succeeded");
        } catch (Exception failure) {
            publish(skillName, versionId, "failed");
            throw failure;
        }
    }

    private void publish(String skillName, String versionId, String status) {
        if (events != null) events.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                System.currentTimeMillis(), "", "", "", "", versionId,
                "installation", status, skillName));
    }

    private static void copyPublicArtifact(Path source, Path target) throws Exception {
        Files.createDirectories(target);
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path relative = source.relativize(path);
                if (relative.toString().equals("artifact.json")) continue;
                Path destination = target.resolve(relative).normalize();
                if (!destination.startsWith(target)) throw new IllegalArgumentException("version path escape");
                if (Files.isDirectory(path)) Files.createDirectories(destination);
                else Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }
    private Path safeTarget(String skillName) {
        if (skillName == null || !skillName.matches("[a-z0-9][a-z0-9-]{0,63}")) throw new IllegalArgumentException("invalid skill name");
        Path target = installedRoot.resolve(skillName).normalize();
        if (!target.startsWith(installedRoot)) throw new IllegalArgumentException("skill install path escape");
        return target;
    }
    private static void defaultMove(Path from, Path to) throws Exception {
        try { Files.move(from, to, StandardCopyOption.ATOMIC_MOVE); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(from, to); }
    }
    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
