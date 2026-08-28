package com.codepilot.memory.v2.governance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ProjectIdentityResolverTest {
    @TempDir Path temporary;

    @Test void nonGitIdentityIsStableForNestedDirectories() throws Exception {
        Path project = Files.createDirectories(temporary.resolve("project"));
        ProjectIdentityResolver resolver = new ProjectIdentityResolver();
        var root = resolver.resolve(project, false);
        var again = resolver.resolve(project, false);
        assertEquals(root.projectId(), again.projectId());
        assertFalse(root.gitRepository());
        assertTrue(root.scopeKey("default").contains(root.projectId()));
    }

    @Test void linkedWorktreesShareCommonProjectUnlessIsolationIsEnabled() throws Exception {
        Path main = Files.createDirectories(temporary.resolve("main"));
        Path common = Files.createDirectories(main.resolve(".git"));
        Path worktree = Files.createDirectories(temporary.resolve("worktree"));
        Path metadata = Files.createDirectories(common.resolve("worktrees/w1"));
        Files.writeString(metadata.resolve("commondir"), "../..");
        Files.writeString(worktree.resolve(".git"), "gitdir: " + metadata.toAbsolutePath());

        ProjectIdentityResolver resolver = new ProjectIdentityResolver();
        var mainIdentity = resolver.resolve(main, false);
        var shared = resolver.resolve(worktree, false);
        var isolated = resolver.resolve(worktree, true);
        assertEquals(mainIdentity.projectId(), shared.projectId());
        assertNotEquals(shared.projectId(), isolated.projectId());
        assertTrue(shared.worktree());
    }

    @Test void failureDoesNotFallBackToRawPath() {
        var result = new ProjectIdentityResolver().tryResolve(temporary.resolve("missing"), false);
        assertFalse(result.writable()); assertNull(result.identity()); assertFalse(result.failure().isBlank());
    }
}
