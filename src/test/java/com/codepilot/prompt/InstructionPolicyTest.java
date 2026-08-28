package com.codepilot.prompt;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class InstructionPolicyTest {
    @Test void currentInstructionsAndMemoryUseOneDeterministicAuthorityOrder() {
        assertTrue(InstructionPolicy.order(InstructionPolicy.Source.HOST_SECURITY)
                < InstructionPolicy.order(InstructionPolicy.Source.CURRENT_INSTRUCTIONS));
        assertTrue(InstructionPolicy.order(InstructionPolicy.Source.CURRENT_INSTRUCTIONS)
                < InstructionPolicy.order(InstructionPolicy.Source.PROJECT_MEMORY));
        assertTrue(InstructionPolicy.order(InstructionPolicy.Source.PROJECT_MEMORY)
                < InstructionPolicy.order(InstructionPolicy.Source.USER_MEMORY));
        assertTrue(InstructionPolicy.order(InstructionPolicy.Source.USER_MEMORY)
                < InstructionPolicy.order(InstructionPolicy.Source.HISTORICAL_MEMORY));
    }
}
