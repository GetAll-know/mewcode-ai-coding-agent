package com.codepilot.memory.v2.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SecureStateDirectoryTest {
    @TempDir Path temporary;

    @Test void rejectsTraversalAndLinkedStateFiles() throws Exception {
        SecureStateDirectory directory = new SecureStateDirectory(temporary.resolve("state"));
        assertThrows(IOException.class, () -> directory.resolveFile("../outside"));
        Path outside = Files.writeString(temporary.resolve("outside"), "data");
        Path linked = directory.root().resolve("events.jsonl");
        try {
            Files.createSymbolicLink(linked, outside);
            assertThrows(IOException.class, () -> directory.resolveFile("events.jsonl"));
        } catch (UnsupportedOperationException | IOException unsupported) {
            // Some Windows environments do not grant symbolic-link creation privileges.
            assertFalse(Files.isSymbolicLink(linked));
        }
    }
}
