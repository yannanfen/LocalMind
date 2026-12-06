package com.localmind.ai.it;

import com.localmind.ai.chat.SpringAiChatCompletionAdapter;
import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 对话适配器与 OpenAI 兼容接口的集成测试（AI-36）。
 *
 * <p>用 JDK 自带的 {@link HttpServer} 在本机随机端口模拟
 * {@code POST /v1/chat/completions} 的 SSE 响应，再通过真实的
 * {@link OpenAiApi} + {@link OpenAiChatModel} + {@link ChatClient} 驱动
 * {@link SpringAiChatCompletionAdapter#stream}，验证 token 流能被正确解析。
 *
 * <p>不启动 Spring 容器、不访问外网；同时注册 {@code /chat/completions}，
 * 兼容不同 Spring AI 小版本的默认 completions 路径。
 *
 * <p>说明：Spring AI 1.1.8 的 {@code OpenAiApi.Builder} 支持 {@code baseUrl}，
 * 因此无需退化为手工装配 WebClient；若未来该 API 形状变化，可改用
 * {@code ChatClient.builder(OpenAiChatModel.builder()...)} 直连 mock server。
 */
class ChatAdapterIntegrationTest {

    private HttpServer server;
    private int port;

    @BeforeEach
    void startMockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions",
                exchange -> respondWithSse(exchange, "你", "好"));
        server.createContext("/chat/completions",
                exchange -> respondWithSse(exchange, "你", "好"));
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stopMockServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void streamsTokensFromOpenAiCompatibleSseResponse() {
        AiProperties properties = new AiProperties();
        properties.getProvider().setBaseUrl("http://127.0.0.1:" + port);
        properties.getProvider().setApiKey("test-key");
        properties.getProvider().setModel("test-model");
        properties.getProvider().setTimeout(Duration.ofSeconds(5));

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(properties.getProvider().getBaseUrl())
                .apiKey(properties.getProvider().getApiKey())
                .build();
        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(OpenAiChatOptions.builder().model("test-model").build())
                .build();
        ChatClient chatClient = ChatClient.builder(chatModel).build();
        SpringAiChatCompletionAdapter adapter = new SpringAiChatCompletionAdapter(chatClient, properties,
                new UsageExtractor());

        List<String> tokens = adapter.stream("你是客服助手", "你好", List.of())
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(tokens).isNotEmpty();
        assertThat(String.join("", tokens)).isEqualTo("你好");
    }

    private static void respondWithSse(HttpExchange exchange, String... tokens) throws IOException {
        try (InputStream request = exchange.getRequestBody()) {
            request.transferTo(OutputStream.nullOutputStream());
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream response = exchange.getResponseBody()) {
            for (String token : tokens) {
                String chunk = "{\"id\":\"chatcmpl-test\",\"object\":\"chat.completion.chunk\","
                        + "\"created\":1,\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"role\":\"assistant\",\"content\":\"" + token + "\"},"
                        + "\"finish_reason\":null}]}";
                response.write(("data: " + chunk + "\n\n").getBytes(StandardCharsets.UTF_8));
                response.flush();
            }
            String stop = "{\"id\":\"chatcmpl-test\",\"object\":\"chat.completion.chunk\","
                    + "\"created\":1,\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{},\"finish_reason\":\"stop\"}]}";
            response.write(("data: " + stop + "\n\n").getBytes(StandardCharsets.UTF_8));
            response.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            response.flush();
        }
    }
}
