package com.codepilot.conversation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PromptContextInjectionTest {
    @Test
    void injectsAssembledContextOnceWithoutFakeAssistantAcknowledgement() {
        var conversation = new ConversationManager();
        conversation.addUserMessage("question");
        conversation.injectPromptContext(List.of("instructions", "memory"));
        conversation.injectPromptContext(List.of("duplicate"));

        assertEquals(2, conversation.size());
        assertEquals("user", conversation.getMessages().getFirst().getRole());
        assertTrue(conversation.getMessages().getFirst().getContent().contains("instructions"));
        assertTrue(conversation.getMessages().stream()
                .noneMatch(message -> message.getContent().contains("keep this context in mind")));
    }
}
