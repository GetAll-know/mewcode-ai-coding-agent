package com.codepilot.memory.v2.governance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/** Resolves stable project identity without accepting an unverified working-directory string. */
public final class ProjectIdentityResolver {
    public ProjectIdentity resolve(Path workingDirectory, boolean isolateWorktree) throws IOException {
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Path start = workingDirectory.toRealPath();
        if (!Files.isDirectory(start)) throw new IOException("project path is not a directory: " + start);
        Path root = findGitRoot(start);
        if (root == null) return identity(start, start, false, false);
        Path marker = root.resolve(".git");
        if (Files.isDirectory(marker, LinkOption.NOFOLLOW_LINKS)) return identity(root, root, true, false);

        Path gitDirectory = parseGitDirectory(marker, root);
        Path commonDirectory = resolveCommonDirectory(gitDirectory);
        boolean worktree = !gitDirectory.equals(commonDirectory);
        if (isolateWorktree || !worktree) return identity(root, root, true, worktree);
        Path sharedRoot = ".git".equals(String.valueOf(commonDirectory.getFileName()))
                ? commonDirectory.getParent() : commonDirectory;
        if (sharedRoot == null || !Files.isDirectory(sharedRoot)) throw new IOException("invalid Git common directory");
        return identity(sharedRoot.toRealPath(LinkOption.NOFOLLOW_LINKS), sharedRoot, true, true);
    }

    public Resolution tryResolve(Path workingDirectory, boolean isolateWorktree) {
        try { return new Resolution(resolve(workingDirectory, isolateWorktree), ""); }
        catch (Exception failure) { return new Resolution(null, "project-identity-unavailable"); }
    }

    private static ProjectIdentity identity(Path identityPath, Path stateRoot, boolean git, boolean worktree) throws IOException {
        String canonical = canonical(identityPath.toRealPath(LinkOption.NOFOLLOW_LINKS));
        return new ProjectIdentity("project-" + sha256(canonical), stateRoot.toRealPath(LinkOption.NOFOLLOW_LINKS), git, worktree);
    }
    private static Path findGitRoot(Path start) throws IOException {
        for (Path current = start; current != null; current = current.getParent()) {
            Path marker = current.resolve(".git");
            if (Files.isSymbolicLink(marker)) throw new IOException("Git marker cannot be a symbolic link");
            if (Files.isDirectory(marker, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return current;
        }
        return null;
    }
    private static Path parseGitDirectory(Path marker, Path root) throws IOException {
        if (Files.isSymbolicLink(marker)) throw new IOException("Git marker cannot be a symbolic link");
        String line = Files.readString(marker, StandardCharsets.UTF_8).trim();
        if (!line.regionMatches(true, 0, "gitdir:", 0, 7)) throw new IOException("invalid Git worktree marker");
        Path value = Path.of(line.substring(7).trim());
        return (value.isAbsolute() ? value : root.resolve(value)).normalize().toRealPath();
    }
    private static Path resolveCommonDirectory(Path gitDirectory) throws IOException {
        Path marker = gitDirectory.resolve("commondir");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return gitDirectory;
        Path value = Path.of(Files.readString(marker, StandardCharsets.UTF_8).trim());
        return (value.isAbsolute() ? value : gitDirectory.resolve(value)).normalize().toRealPath();
    }
    private static String canonical(Path path) {
        String value = path.toString().replace('\\', '/');
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                ? value.toLowerCase(Locale.ROOT) : value;
    }
    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    public record ProjectIdentity(String projectId, Path projectStateRoot, boolean gitRepository, boolean worktree) {
        public ProjectIdentity {
            if (projectId == null || projectId.isBlank()) throw new IllegalArgumentException("projectId is required");
            Objects.requireNonNull(projectStateRoot, "projectStateRoot");
        }
        public String scopeKey(String profileId) {
            if (profileId == null || profileId.isBlank()) throw new IllegalArgumentException("profileId is required");
            return "profile:" + profileId + ":project:" + projectId;
        }
    }
    public record Resolution(ProjectIdentity identity, String failure) {
        public boolean writable() { return identity != null; }
    }
}
