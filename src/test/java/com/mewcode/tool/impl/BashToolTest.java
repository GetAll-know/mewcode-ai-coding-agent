package com.mewcode.tool.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BashToolTest {

    @Test
    void systemPropertyOverridesExecutableResolution() {
        String previous = System.getProperty("mewcode.bash");
        try {
            System.setProperty("mewcode.bash", "C:\\tools\\git-bash.exe");
            assertEquals("C:\\tools\\git-bash.exe", BashTool.resolveBashExecutable());
        } finally {
            if (previous == null) {
                System.clearProperty("mewcode.bash");
            } else {
                System.setProperty("mewcode.bash", previous);
            }
        }
    }
}
