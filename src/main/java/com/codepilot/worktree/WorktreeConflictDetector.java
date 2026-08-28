package com.codepilot.worktree;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Fail-closed merge gate for parallel Agent worktrees. It builds each
 * worktree's changed-path set and reports paths written by more than one
 * branch. This detects deterministic file-level conflicts before merge;
 * semantic conflicts across different files still require review and tests.
 */
public final class WorktreeConflictDetector {
    public record ChangeSet(String branch, Set<String> changedPaths, boolean complete) {
        public ChangeSet {
            changedPaths = changedPaths == null ? Set.of() : Set.copyOf(changedPaths);
        }
    }

    public record ConflictReport(boolean safeToMerge, boolean inspectionComplete,
                                 Map<String, List<String>> conflictingPaths,
                                 Map<String, Set<String>> branchChanges) {}

    private WorktreeConflictDetector() {}

    public static ChangeSet inspect(String branch, String worktreePath, String baseRef) {
        if (branch == null || branch.isBlank() || worktreePath == null
                || worktreePath.isBlank() || baseRef == null || baseRef.isBlank()) {
            return new ChangeSet(branch == null ? "" : branch, Set.of(), false);
        }
        LinkedHashSet<String> paths = new LinkedHashSet<>();
        boolean complete = addGitPaths(paths, worktreePath,
                "diff", "--name-only", baseRef + "..HEAD")
                && addGitPaths(paths, worktreePath, "diff", "--name-only", "HEAD")
                && addGitPaths(paths, worktreePath,
                "ls-files", "--others", "--exclude-standard");
        return new ChangeSet(branch, paths, complete);
    }

    public static ConflictReport detect(Collection<ChangeSet> changeSets) {
        Map<String, Set<String>> branchChanges = new LinkedHashMap<>();
        Map<String, List<String>> writersByPath = new LinkedHashMap<>();
        boolean complete = true;
        if (changeSets == null) complete = false;
        if (changeSets != null) {
            for (ChangeSet changeSet : changeSets) {
                if (changeSet == null || !changeSet.complete()
                        || changeSet.branch() == null || changeSet.branch().isBlank()) {
                    complete = false;
                    continue;
                }
                LinkedHashSet<String> normalized = new LinkedHashSet<>();
                for (String path : changeSet.changedPaths()) {
                    String value = normalize(path);
                    if (!value.isBlank()) normalized.add(value);
                }
                branchChanges.put(changeSet.branch(), Set.copyOf(normalized));
                for (String path : normalized) {
                    writersByPath.computeIfAbsent(path, ignored -> new ArrayList<>())
                            .add(changeSet.branch());
                }
            }
        }
        Map<String, List<String>> conflicts = new LinkedHashMap<>();
        for (var entry : writersByPath.entrySet()) {
            if (entry.getValue().size() > 1) {
                conflicts.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
        }
        return new ConflictReport(complete && conflicts.isEmpty(), complete,
                Map.copyOf(conflicts), Map.copyOf(branchChanges));
    }

    private static boolean addGitPaths(Set<String> target, String worktreePath, String... args) {
        String output = runGit(worktreePath, args);
        if (output == null) return false;
        for (String line : output.split("\\R")) {
            String normalized = normalize(line);
            if (!normalized.isBlank()) target.add(normalized);
        }
        return true;
    }

    private static String runGit(String worktreePath, String... args) {
        try {
            String[] command = new String[args.length + 1];
            command[0] = "git";
            System.arraycopy(args, 0, command, 1, args.length);
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(Path.of(worktreePath).toFile());
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            builder.redirectErrorStream(true);
            Process process = builder.start();
            String output;
            try (InputStream input = process.getInputStream()) {
                output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 ? output : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String normalize(String path) {
        if (path == null) return "";
        String value = path.strip().replace('\\', '/');
        while (value.startsWith("./")) value = value.substring(2);
        return value;
    }
}
