package com.codepilot.llm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StreamContractValidatorTest {
    private static final List<String> PROTOCOLS = List.of("anthropic", "openai", "openai-compatible");

    @Test
    void acceptsNormalizedLifecycleForAllProtocols() {
        List<StreamEvent> trace = List.of(
                new StreamEvent.TextDelta("answer"),
                new StreamEvent.ThinkingDelta("plan"),
                new StreamEvent.ThinkingComplete("plan", "signature"),
                new StreamEvent.ToolCallStart("call-1", "ReadFile"),
                new StreamEvent.ToolCallDelta("call-1", "{\"file_path\":"),
                new StreamEvent.ToolCallComplete("call-1", "ReadFile", Map.of("file_path", "README.md")),
                new StreamEvent.StreamEnd("tool_use", 10, 5, 2, 1));

        for (String protocol : PROTOCOLS) {
            var validator = new StreamContractValidator(protocol);
            for (StreamEvent event : trace) {
                assertTrue(validator.accept(event).isEmpty(), protocol + " rejected " + event);
            }
        }
    }

    @Test
    void acceptsErrorAsTheEighthTerminalEventForAllProtocols() {
        for (String protocol : PROTOCOLS) {
            var validator = new StreamContractValidator(protocol);
            assertTrue(validator.accept(new StreamEvent.Error("provider unavailable")).isEmpty());
            var violation = validator.accept(new StreamEvent.TextDelta("late"));
            assertTrue(violation.isPresent());
            assertEquals("EVENT_AFTER_TERMINAL", violation.get().code());
        }
    }

    @Test
    void rejectsMalformedToolLifecyclesForAllProtocols() {
        for (String protocol : PROTOCOLS) {
            var orphanDelta = new StreamContractValidator(protocol)
                    .accept(new StreamEvent.ToolCallDelta("{}"));
            assertEquals("ORPHAN_TOOL_DELTA", orphanDelta.orElseThrow().code());

            var incomplete = new StreamContractValidator(protocol);
            assertTrue(incomplete.accept(new StreamEvent.ToolCallStart("call-1", "ReadFile")).isEmpty());
            assertEquals("INCOMPLETE_TOOL_CALL",
                    incomplete.accept(new StreamEvent.StreamEnd("end", 1, 1)).orElseThrow().code());

            var parallel = new StreamContractValidator(protocol);
            assertTrue(parallel.accept(new StreamEvent.ToolCallStart("call-1", "ReadFile")).isEmpty());
            assertTrue(parallel.accept(new StreamEvent.ToolCallStart("call-2", "Grep")).isEmpty());
            assertEquals("AMBIGUOUS_TOOL_DELTA",
                    parallel.accept(new StreamEvent.ToolCallDelta("{}"))
                            .orElseThrow().code());

            var negativeUsage = new StreamContractValidator(protocol)
                    .accept(new StreamEvent.StreamEnd("end", -1, 1));
            assertEquals("NEGATIVE_USAGE", negativeUsage.orElseThrow().code());
        }
    }
}
