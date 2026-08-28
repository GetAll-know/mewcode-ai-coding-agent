package com.codepilot.permission;

import com.codepilot.tool.Tool;

import java.util.Map;
import java.util.Objects;

/** A child-agent permission view that can preserve or tighten, but never widen, parent decisions. */
public final class InheritedPermissionChecker extends PermissionChecker {
    private final PermissionChecker parent;
    private volatile PermissionMode childMode;

    public InheritedPermissionChecker(PermissionChecker parent) {
        super(PermissionMode.DEFAULT, null);
        this.parent = Objects.requireNonNull(parent, "parent permission checker");
        this.childMode = parent.getMode();
    }

    @Override
    public CheckResult check(Tool tool, Map<String, Object> args) {
        CheckResult parentResult = parent.check(tool, args);
        if (parentResult.decision() == PermissionMode.Decision.DENY) return parentResult;
        if (parentResult.decision() == PermissionMode.Decision.ASK
                || childMode.decide(tool.category()) != PermissionMode.Decision.ALLOW) {
            return CheckResult.deny("Sub-agent cannot request broader permission");
        }
        return parentResult;
    }

    @Override public PermissionMode getMode() { return childMode; }

    @Override public void setMode(PermissionMode mode) {
        childMode = Objects.requireNonNull(mode, "sub-agent permission mode");
    }

    @Override public void setPlanFilePath(String path) { }

    @Override public void addAllowAlwaysRule(String toolName, String content) { }

    @Override
    public String describeToolAction(String toolName, Map<String, Object> args) {
        return parent.describeToolAction(toolName, args);
    }
}
