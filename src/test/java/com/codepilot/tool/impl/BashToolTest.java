package com.codepilot.tool.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BashToolTest {

    @Test
    void systemPropertyOverridesExecutableResolution() {
        String previous = System.getProperty("codepilot.bash");
        try {
            System.setProperty("codepilot.bash", "C:\\tools\\git-bash.exe");
            assertEquals("C:\\tools\\git-bash.exe", BashTool.resolveBashExecutable());
        } finally {
            if (previous == null) {
                System.clearProperty("codepilot.bash");
            } else {
                System.setProperty("codepilot.bash", previous);
            }
        }
    }
}
