package com.codepilot.runtime.spi;

import java.util.List;

public interface CommandContributor {
    String id();
    default int order() { return 100; }
    List<CommandContribution> commands();
}
