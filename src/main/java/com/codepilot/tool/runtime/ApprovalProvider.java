package com.codepilot.tool.runtime;

public interface ApprovalProvider {
    enum Decision { ALLOW, ALLOW_ALWAYS, DENY }

    Decision request(ToolExecution execution, String description) throws Exception;
}
