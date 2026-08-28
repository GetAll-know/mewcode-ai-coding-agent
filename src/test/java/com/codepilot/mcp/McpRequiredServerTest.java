package com.codepilot.mcp;

import com.codepilot.config.McpServerConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class McpRequiredServerTest {
    @Test
    void optionalFailureIsReportedWithoutPreventingStartup() {
        var optional = invalid("optional-server", false);

        var result = new McpManager(List.of(optional)).connectAll();

        assertEquals(1, result.failures().size());
        assertFalse(result.failures().getFirst().required());
        assertTrue(result.errors().getFirst().contains("optional"));
    }

    @Test
    void requiredFailureStopsStartupWithoutLeakingConfigurationValues() {
        var required = invalid("required-server", true);
        required.setHeaders(java.util.Map.of("Authorization", "secret-value"));

        var failure = assertThrows(McpManager.RequiredServerConnectionException.class,
                () -> new McpManager(List.of(required)).connectAll());

        assertEquals("required-server", failure.failures().getFirst().serverName());
        assertTrue(failure.failures().getFirst().required());
        assertFalse(failure.toString().contains("secret-value"));
    }

    private static McpServerConfig invalid(String name, boolean required) {
        var config = new McpServerConfig();
        config.setName(name);
        config.setRequired(required);
        return config;
    }
}
