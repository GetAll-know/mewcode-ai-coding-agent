


package com.mewcode.llm;

import com.mewcode.config.ProviderConfig;
import com.mewcode.conversation.ConversationManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;

public interface LlmClient {

    BlockingQueue<StreamEvent> stream(ConversationManager conv, List<Map<String, Object>> tools);

    default void setMaxOutputTokens(int tokens) {}

    static LlmClient create(ProviderConfig cfg, String systemPrompt) {
        return com.mewcode.llm.provider.LlmProviderRegistry
                .fromConfig(cfg).createClient(systemPrompt);
    }
}
