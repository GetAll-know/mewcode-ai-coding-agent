package com.codepilot.tui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TuiStartupContractTest {
    @Test void productionEntryConfiguresTerminalBeforeCreatingProgram() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/codepilot/CodePilot.java"));
        int windowsBootstrap = source.indexOf("TerminalSupport.relaunchWindowsUtf8(args)");
        int terminalSetup = source.indexOf("TerminalSupport.configureConsole()");
        int programCreation = source.indexOf("new Program(model,");
        assertTrue(windowsBootstrap >= 0);
        assertTrue(terminalSetup > windowsBootstrap);
        assertTrue(terminalSetup >= 0);
        assertTrue(programCreation > terminalSetup);
        assertTrue(source.contains("ProgramOption.withAltScreen()"));
        assertTrue(source.contains("ProgramOption.withFps(20)"));
        assertTrue(source.contains("TerminalSupport.routeLogsToFile"));
        assertFalse(source.contains("System.out.print(\"\\033[?25"));
    }

    @Test void markdownOutputUsesTerminalAwareWrapping() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/codepilot/tui/MarkdownRenderer.java"));
        assertTrue(source.contains("TerminalText.wrapAnsi"));
    }

    @Test void singleProviderInitializationDoesNotWaitForResizeOrKeyboardInput() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/codepilot/tui/CodePilotModel.java"));
        assertTrue(source.contains("return InitializeRuntimeMessage::new"));
        assertTrue(source.contains("msg instanceof InitializeRuntimeMessage"));
    }
}
