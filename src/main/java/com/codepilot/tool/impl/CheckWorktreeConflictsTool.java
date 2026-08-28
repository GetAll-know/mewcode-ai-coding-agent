package com.codepilot.tool.impl;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolResult;
import com.codepilot.worktree.WorktreeConflictDetector;
import com.codepilot.worktree.WorktreeManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exposes the fail-closed worktree write-set merge gate to the Agent. */
public final class CheckWorktreeConflictsTool implements Tool {
    private final WorktreeManager manager;

    public CheckWorktreeConflictsTool(WorktreeManager manager) {
        this.manager = manager;
    }

    @Override public String name() { return "CheckWorktreeConflicts"; }
    @Override public ToolCategory category() { return ToolCategory.READ; }
    @Override public boolean shouldDefer() { return true; }

    @Override
    public String description() {
        return "Check tracked Agent worktrees for overlapping changed files before merge. "
                + "Returns unsafe when any worktree cannot be inspected.";
    }

    @Override
    public Map<String, Object> schema() {
        return Map.of(
                "name", name(),
                "description", description(),
                "input_schema", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "branches", Map.of("type", "array",
                                        "items", Map.of("type", "string"),
                                        "description", "Tracked worktree branches to compare"),
                                "base_ref", Map.of("type", "string",
                                        "description", "Common base commit used to calculate changes")),
                        "required", List.of("branches", "base_ref")));
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        if (!(args.get("branches") instanceof List<?> rawBranches)
                || !(args.get("base_ref") instanceof String baseRef) || baseRef.isBlank()) {
            return ToolResult.error("Error: branches and base_ref are required");
        }
        List<WorktreeConflictDetector.ChangeSet> changeSets = new ArrayList<>();
        for (Object raw : rawBranches) {
            if (!(raw instanceof String branch) || branch.isBlank()) {
                return ToolResult.error("Error: every branch must be a non-blank string");
            }
            var info = manager.get(branch);
            if (info.isEmpty()) {
                return ToolResult.error("Unsafe: worktree is not tracked: " + branch);
            }
            changeSets.add(WorktreeConflictDetector.inspect(
                    branch, info.get().path(), baseRef));
        }
        var report = WorktreeConflictDetector.detect(changeSets);
        if (!report.inspectionComplete()) {
            return ToolResult.error("Unsafe: at least one worktree could not be inspected");
        }
        if (!report.safeToMerge()) {
            return ToolResult.error("Write-set conflicts detected: " + report.conflictingPaths());
        }
        return ToolResult.success("No overlapping changed files across "
                + changeSets.size() + " worktrees.");
    }
}
