// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.tool.impl;

import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolResult;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class BashTool implements Tool {

    private static final int MAX_TIMEOUT = 600;

    private static final String DESCRIPTION = """
            Execute a shell command and return stdout and stderr.

            IMPORTANT: Avoid using this tool to run cat, head, tail, sed, awk, or echo commands. \
            Instead use the dedicated ReadFile, EditFile, or WriteFile tools which provide a better experience.

            Usage notes:
            - The working directory persists between commands, but shell state does not.
            - Always quote file paths containing spaces with double quotes.
            - Try to maintain your current working directory using absolute paths; avoid cd unless the user explicitly requests it.
            - Optional timeout in seconds (max 600). Default is 120s.
            - When issuing multiple independent commands, make separate parallel tool calls instead of chaining with &&.
            - Use && to chain sequential dependent commands. Use ; only when you don't care if earlier commands fail.
            - DO NOT use newlines to separate commands.

            Git Safety Protocol:
            - NEVER run destructive git commands (push --force, reset --hard, checkout ., clean -f, branch -D) unless the user explicitly requests it.
            - NEVER skip hooks (--no-verify) unless the user explicitly requests it.
            - Prefer creating a new commit rather than amending an existing one.
            - Before running destructive operations, consider safer alternatives.

            Avoid unnecessary sleep commands. Do not retry failing commands in a sleep loop — diagnose the root cause instead.
            When using find, search from "." or a specific path, not "/" — scanning the full filesystem is too expensive.""";

    @Override
    public String name() {
        return "Bash";
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.COMMAND;
    }

    @Override
    public Map<String, Object> schema() {
        return Map.of(
                "name", name(),
                "description", description(),
                "input_schema", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "command", Map.of("type", "string", "description", "Shell command to execute"),
                                "timeout", Map.of("type", "integer", "description", "Timeout in seconds (max 600)", "default", 120)
                        ),
                        "required", List.of("command")
                )
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        String command = stringArg(args, "command", "");
        if (command.isEmpty()) {
            return ToolResult.error("Error: command is required");
        }

        String lowerCommand = command.toLowerCase(java.util.Locale.ROOT);
        if (Boolean.parseBoolean(System.getProperty("codepilot.team.evaluation", "false"))
                && !Boolean.parseBoolean(System.getProperty("codepilot.team.reportsReady", "false"))
                && (lowerCommand.contains("gradlew") || lowerCommand.contains("mvnw")
                    || lowerCommand.contains("mvn "))) {
            return ToolResult.error(
                    "Team validation is blocked until every teammate has published its initial report and shared changed paths. "
                            + "Wait for the team notification, inspect the combined diff, then run the build once.");
        }

        int timeout = intArg(args, "timeout", 120);
        if (timeout > MAX_TIMEOUT) {
            timeout = MAX_TIMEOUT;
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(resolveBashExecutable(), "-c", command);
            pb.redirectErrorStream(false);
            Process process = pb.start();

            // Drain both pipes concurrently. Reading one pipe to completion before
            // the other can deadlock Gradle and other verbose child processes.
            var stdoutBytes = new ByteArrayOutputStream();
            var stderrBytes = new ByteArrayOutputStream();
            Thread stdoutReader = Thread.startVirtualThread(() -> copy(process.getInputStream(), stdoutBytes));
            Thread stderrReader = Thread.startVirtualThread(() -> copy(process.getErrorStream(), stderrBytes));
            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            // A shell may leave descendant handles open even after the parent is
            // forcibly terminated. Never let pipe-draining threads extend the
            // tool call beyond its declared timeout.
            stdoutReader.join(finished ? 5000L : 1000L);
            stderrReader.join(finished ? 5000L : 1000L);
            if (stdoutReader.isAlive()) {
                stdoutReader.interrupt();
            }
            if (stderrReader.isAlive()) {
                stderrReader.interrupt();
            }
            if (!finished) {
                return ToolResult.error("Error: command timed out after " + timeout + "s");
            }

            int exitCode = process.exitValue();

            String stdout = stdoutBytes.toString();
            String stderr = stderrBytes.toString();

            var sb = new StringBuilder();
            sb.append("$ ").append(command).append('\n');
            if (!stdout.isEmpty()) {
                sb.append(stdout);
                if (!stdout.endsWith("\n")) {
                    sb.append('\n');
                }
            }
            if (!stderr.isEmpty()) {
                sb.append("STDERR: ").append(stderr);
                if (!stderr.endsWith("\n")) {
                    sb.append('\n');
                }
            }
            sb.append("(exit code ").append(exitCode).append(')');

            return new ToolResult(sb.toString(), exitCode != 0);

        } catch (IOException e) {
            return ToolResult.error("Error executing command: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ToolResult.error("Error: command interrupted");
        }
    }

    private static void copy(InputStream source, ByteArrayOutputStream target) {
        try (source) {
            source.transferTo(target);
        } catch (IOException ignored) {
            // The process may be forcibly terminated after a timeout.
        }
    }

    private static String stringArg(Map<String, Object> args, String key, String def) {
        var v = args.get(key);
        return v instanceof String s ? s : def;
    }

    private static int intArg(Map<String, Object> args, String key, int def) {
        var v = args.get(key);
        if (v instanceof Number n) return n.intValue();
        return def;
    }

    static String resolveBashExecutable() {
        String property = System.getProperty("codepilot.bash");
        if (property != null && !property.isBlank()) return property;
        String environment = System.getenv("CODEPILOT_BASH");
        if (environment != null && !environment.isBlank()) return environment;
        return "bash";
    }
}
