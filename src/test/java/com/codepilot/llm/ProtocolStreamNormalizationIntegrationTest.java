package com.codepilot.llm;

import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ProtocolStreamNormalizationIntegrationTest {

    @Test
    void anthropicNativeStreamBecomesUnifiedTextAndTerminalEvents() throws Exception {
        String stream = """
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-test","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":12,"cache_creation_input_tokens":2,"cache_read_input_tokens":3,"output_tokens":1}}}

                event: content_block_start
                data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"anthropic text"}}

                event: content_block_stop
                data: {"type":"content_block_stop","index":0}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"input_tokens":12,"cache_creation_input_tokens":2,"cache_read_input_tokens":3,"output_tokens":5}}

                event: message_stop
                data: {"type":"message_stop"}

                """;
        HttpServer server = streamServer("/v1/messages", stream);
        try {
            var events = drain(new AnthropicClient(config("anthropic", server), "system")
                    .stream(conversation(), List.of()));
            assertNormalized(events, "anthropic text", "end_turn", 12, 5, 3, 2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiNativeStreamBecomesUnifiedTextAndTerminalEvents() throws Exception {
        String stream = """
                event: response.output_text.delta
                data: {"type":"response.output_text.delta","content_index":0,"delta":"openai text","item_id":"msg_1","logprobs":[],"output_index":0,"sequence_number":1}

                event: response.completed
                data: {"type":"response.completed","sequence_number":2,"response":{"id":"resp_1","object":"response","created_at":1741476542,"status":"completed","background":false,"error":null,"incomplete_details":null,"instructions":null,"max_output_tokens":100,"max_tool_calls":null,"model":"gpt-4o","output":[],"parallel_tool_calls":true,"previous_response_id":null,"prompt":null,"prompt_cache_key":null,"reasoning":{"effort":null,"summary":null},"safety_identifier":null,"service_tier":"default","store":true,"temperature":1.0,"text":{"format":{"type":"text"}},"tool_choice":"auto","tools":[],"top_logprobs":0,"top_p":1.0,"truncation":"disabled","usage":{"input_tokens":12,"input_tokens_details":{"cached_tokens":3},"output_tokens":5,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":17},"user":null,"metadata":{}}}

                """;
        HttpServer server = streamServer("/responses", stream);
        try {
            var events = drain(new OpenAiClient(config("openai", server), "system")
                    .stream(conversation(), List.of()));
            assertNormalized(events, "openai text", "end_turn", 9, 5, 3, 0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiCompatibleStreamBecomesUnifiedTextAndTerminalEvents() throws Exception {
        String stream = """
                data: {"choices":[{"delta":{"content":"compatible text"},"finish_reason":null}]}

                data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

                data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":5,"prompt_tokens_details":{"cached_tokens":3}}}

                data: [DONE]

                """;
        HttpServer server = streamServer("/chat/completions", stream);
        try {
            var events = drain(new OpenAiCompatClient(config("openai-compat", server), "system")
                    .stream(conversation(), List.of()));
            assertNormalized(events, "compatible text", "end_turn", 9, 5, 3, 0);
        } finally {
            server.stop(0);
        }
    }

    private static void assertNormalized(List<StreamEvent> events, String text,
                                         String stopReason, int input, int output,
                                         int cacheRead, int cacheCreation) {
        assertFalse(events.stream().anyMatch(StreamEvent.Error.class::isInstance), events.toString());
        assertEquals(List.of(text), events.stream()
                .filter(StreamEvent.TextDelta.class::isInstance)
                .map(StreamEvent.TextDelta.class::cast)
                .map(StreamEvent.TextDelta::text).toList());
        StreamEvent.StreamEnd end = events.stream()
                .filter(StreamEvent.StreamEnd.class::isInstance)
                .map(StreamEvent.StreamEnd.class::cast).findFirst().orElseThrow();
        assertEquals(stopReason, end.stopReason());
        assertEquals(input, end.inputTokens());
        assertEquals(output, end.outputTokens());
        assertEquals(cacheRead, end.cacheReadTokens());
        assertEquals(cacheCreation, end.cacheCreationTokens());
    }

    private static List<StreamEvent> drain(java.util.concurrent.BlockingQueue<StreamEvent> queue)
            throws Exception {
        var events = new ArrayList<StreamEvent>();
        while (true) {
            StreamEvent event = queue.poll(5, TimeUnit.SECONDS);
            assertNotNull(event, "stream did not terminate");
            events.add(event);
            if (event instanceof StreamEvent.StreamEnd || event instanceof StreamEvent.Error) {
                return List.copyOf(events);
            }
        }
    }

    private static ConversationManager conversation() {
        var conversation = new ConversationManager();
        conversation.addUserMessage("hello");
        return conversation;
    }

    private static ProviderConfig config(String protocol, HttpServer server) {
        var config = new ProviderConfig();
        config.setName("test-" + protocol);
        config.setProtocol(protocol);
        config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        config.setModel("anthropic".equals(protocol) ? "claude-test" : "gpt-4o");
        config.setApiKey("test-key");
        return config;
    }

    private static HttpServer streamServer(String streamPath, String stream) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals(streamPath)) {
                respond(exchange, 200, "text/event-stream", stream);
            } else {
                respond(exchange, 404, "application/json", "{\"error\":{\"message\":\"not found\"}}");
            }
        });
        server.start();
        return server;
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var response = exchange.getResponseBody()) {
            response.write(bytes);
        }
    }
}
