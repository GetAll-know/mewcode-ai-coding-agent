


package com.codepilot.llm;

import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;

public interface LlmClient {

    BlockingQueue<StreamEvent> stream(ConversationManager conv, List<Map<String, Object>> tools);

    default void setMaxOutputTokens(int tokens) {}

    static LlmClient create(ProviderConfig cfg, String systemPrompt) {
        return com.codepilot.llm.provider.LlmProviderRegistry
                .fromConfig(cfg).createClient(systemPrompt);
    }
}
