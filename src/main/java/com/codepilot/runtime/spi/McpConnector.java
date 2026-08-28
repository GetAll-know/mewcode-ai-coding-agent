package com.codepilot.runtime.spi;

import com.codepilot.mcp.McpManager;

public interface McpConnector extends AutoCloseable {
    McpManager.ConnectResult connectAll();
    @Override void close();
}
