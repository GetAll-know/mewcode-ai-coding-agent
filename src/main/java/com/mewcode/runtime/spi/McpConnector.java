package com.mewcode.runtime.spi;

import com.mewcode.mcp.McpManager;

public interface McpConnector extends AutoCloseable {
    McpManager.ConnectResult connectAll();
    @Override void close();
}
