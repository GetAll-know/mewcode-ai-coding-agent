package com.codepilot.tui;

import com.williamcallahan.tui4j.compat.lipgloss.Renderer;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/** Terminal preparation that must run before TUI4J initializes JLine. */
public final class TerminalSupport {
    private static final String BOOTSTRAP_ENV = "CODEPILOT_UTF8_BOOTSTRAPPED";
    private static volatile boolean loggingConfigured;

    private TerminalSupport() { }

    /**
     * Restarts the Windows process once so JVM/JLine inherit UTF-8 from startup.
     * TERM=screen also disables TUI4J's unsupported OSC/cursor probe on Windows.
     *
     * @return child exit code, or {@code null} when this process should continue
     */
    public static Integer relaunchWindowsUtf8(String[] args) {
        if (!isWindows() || "1".equals(System.getenv(BOOTSTRAP_ENV))) return null;
        try {
            switchWindowsConsoleToUtf8();
            Path javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java.exe");
            var command = new java.util.ArrayList<String>();
            command.add(javaExecutable.toString());
            command.add("-Dfile.encoding=UTF-8");
            command.add("-Dstdout.encoding=UTF-8");
            command.add("-Dstderr.encoding=UTF-8");
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add("com.codepilot.CodePilot");
            if (args != null) java.util.Collections.addAll(command, args);

            var builder = new ProcessBuilder(command).inheritIO();
            builder.environment().put(BOOTSTRAP_ENV, "1");
            builder.environment().put("TERM", "screen-256color");
            Process child = builder.start();
            return child.waitFor();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return 130;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void configureConsole() {
        System.setProperty("org.jline.terminal.encoding", StandardCharsets.UTF_8.name());
        if (isWindows()) {
            switchWindowsConsoleToUtf8();
        }
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true,
                StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true,
                StandardCharsets.UTF_8));

        // TUI4J otherwise probes OSC 11 + cursor position. Windows Terminal can
        // return those bytes after raw-mode startup, where they become visible input.
        Renderer.defaultRenderer().setHasDarkBackground(true);
    }

    public static synchronized void routeLogsToFile(Path workDir) {
        if (loggingConfigured) return;
        try {
            Path logDir = workDir.resolve(".codepilot").resolve("logs");
            Files.createDirectories(logDir);
            Logger root = Logger.getLogger("");
            for (var handler : root.getHandlers()) {
                if (handler instanceof ConsoleHandler) {
                    root.removeHandler(handler);
                }
            }
            String logPattern = "codepilot-" + ProcessHandle.current().pid() + "-%g.log";
            var file = new FileHandler(logDir.resolve(logPattern).toString(),
                    1_000_000, 3, true);
            file.setEncoding(StandardCharsets.UTF_8.name());
            file.setFormatter(new SimpleFormatter());
            root.addHandler(file);
            loggingConfigured = true;
        } catch (Exception failure) {
            // Logging must never prevent the interactive application from starting.
        }
    }

    private static void switchWindowsConsoleToUtf8() {
        try {
            Process process = new ProcessBuilder("cmd.exe", "/d", "/c", "chcp 65001 >nul")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy();
        } catch (Exception ignored) {
            // UTF-8 PrintStreams still improve redirected and modern-terminal output.
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
