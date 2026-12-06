package com.localmind.ai.chat;

import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 对话适配器韧性测试（VR-11）。
 *
 * <p>用 JDK 自带的 {@link HttpServer} 在本机随机端口模拟 OpenAI 兼容的
 * {@code POST /v1/chat/completions}，通过真实的 {@link OpenAiApi} +
 * {@link OpenAiChatModel} + {@link ChatClient} 驱动
 * {@link SpringAiChatCompletionAdapter}，覆盖四类重试/降级语义：
 *
 * <ol>
 *   <li>首次 500、第二次 200：重试一次后成功，且总共只请求 2 次；</li>
 *   <li>连续两次 500：重试耗尽，抛 INTERNAL；</li>
 *   <li>401：不重试，直接抛 INTERNAL 鉴权失败；</li>
 *   <li>已发出首个 chunk 后连接中断：不再重试，直接把错误抛给调用方。</li>
 * </ol>
 *
 * <p>不启动 Spring 容器、不访问外网。
 */
class ChatAdapterResilienceTest {

    /** 测试用超时，远小于默认 60s，避免用例变慢。 */
    private static final Duration CHAT_TIMEOUT = Duration.ofSeconds(10);

    /** 等待整个流的兜底时间，必须大于一次重试的 500ms 退避。 */
    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(20);

    private HttpServer server;
    private int port;

    /** 实际到达 mock 服务端的请求次数（含重试）。 */
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void resetCounter() {
        calls.set(0);
    }

    @AfterEach
    void stopMockServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    // ------------------------------------------------------------------
    // VR-11 要求的四个用例
    // ------------------------------------------------------------------

    @Test
    void retriesOnceOnServerErrorAndSucceeds() throws IOException {
        startServer(exchange -> {
            if (calls.get() == 1) {
                respondWithError(exchange, 500, "upstream boom");
            } else {
                respondWithSse(exchange, "你", "好");
            }
        });

        List<String> tokens = newAdapter().stream("你是客服助手", "你好", List.of())
                .collectList()
                .block(BLOCK_TIMEOUT);

        assertThat(tokens).isNotNull();
        assertThat(String.join("", tokens)).isEqualTo("你好");
        assertThat(calls).as("首次 500 + 第二次成功只应请求 2 次").hasValue(2);
    }

    @Test
    void failsWithInternalAfterRetryExhausted() throws IOException {
        startServer(exchange -> respondWithError(exchange, 500, "upstream boom"));

        BizException error = captureBizException(() -> newAdapter()
                .stream("你是客服助手", "你好", List.of())
                .collectList()
                .block(BLOCK_TIMEOUT));

        assertThat(error).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(error.getMessage())
                .isEqualTo(SpringAiChatCompletionAdapter.MESSAGE_UNAVAILABLE);
        assertThat(calls).as("两次 500 后重试耗尽，共请求 2 次").hasValue(2);
    }

    @Test
    void doesNotRetryOnUnauthorized() throws IOException {
        startServer(exchange -> respondWithError(exchange, 401, "invalid api key"));

        BizException error = captureBizException(() -> newAdapter()
                .stream("你是客服助手", "你好", List.of())
                .collectList()
                .block(BLOCK_TIMEOUT));

        assertThat(error).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(error.getMessage())
                .isEqualTo(SpringAiChatCompletionAdapter.MESSAGE_UNAUTHORIZED);
        assertThat(calls).as("401 属于 4xx，不重试").hasValue(1);
    }

    @Test
    void doesNotRetryAfterFirstChunkEmitted() throws IOException {
        startServer(ChatAdapterResilienceTest::respondFirstChunkThenAbort);

        List<String> received = new CopyOnWriteArrayList<>();
        BizException error = captureBizException(() -> newAdapter()
                .stream("你是客服助手", "你好", List.of())
                .doOnNext(received::add)
                .doOnError(ignored -> { })
                .blockLast(BLOCK_TIMEOUT));

        assertThat(error).isNotNull();
        assertThat(received).as("首个 chunk 已到达客户端").contains("你");
        assertThat(calls).as("已发出增量后失败不重试").hasValue(1);
    }

    // ------------------------------------------------------------------
    // 补充：超时映射（无需网络）
    // ------------------------------------------------------------------

    @Test
    void mapsTimeoutToTimeoutMessage() {
        BizException error = newAdapter().mapException(new TimeoutException("read timeout"));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(error.getMessage())
                .isEqualTo(SpringAiChatCompletionAdapter.MESSAGE_TIMEOUT);
    }

    // ------------------------------------------------------------------
    // 装配与 mock 服务端
    // ------------------------------------------------------------------

    private void startServer(HttpHandler responder) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpHandler handler = exchange -> {
            calls.incrementAndGet();
            responder.handle(exchange);
        };
        // 兼容不同 Spring AI 小版本的默认 completions 路径。
        server.createContext("/v1/chat/completions", handler);
        server.createContext("/chat/completions", handler);
        server.start();
        port = server.getAddress().getPort();
    }

    private SpringAiChatCompletionAdapter newAdapter() {
        AiProperties properties = new AiProperties();
        properties.getProvider().setBaseUrl("http://127.0.0.1:" + port);
        properties.getProvider().setApiKey("test-key");
        properties.getProvider().setModel("test-model");
        properties.getChat().setTimeout(CHAT_TIMEOUT);

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(properties.getProvider().getBaseUrl())
                .apiKey(properties.getProvider().getApiKey())
                .build();
        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(OpenAiChatOptions.builder().model("test-model").build())
                .build();
        ChatClient chatClient = ChatClient.builder(chatModel).build();
        return new SpringAiChatCompletionAdapter(chatClient, properties, new UsageExtractor());
    }

    private static void respondWithError(HttpExchange exchange, int status, String message)
            throws IOException {
        drainRequest(exchange);
        byte[] body = ("{\"error\":{\"message\":\"" + message + "\",\"type\":\"test_error\"}}")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream response = exchange.getResponseBody()) {
            response.write(body);
        }
    }

    private static void respondWithSse(HttpExchange exchange, String... tokens) throws IOException {
        drainRequest(exchange);
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream response = exchange.getResponseBody()) {
            for (String token : tokens) {
                response.write(sseContentEvent(token));
                response.flush();
            }
            response.write(sseStopEvent());
            response.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            response.flush();
        }
    }

    /**
     * 发出首个 SSE 片段后提前断开连接。
     *
     * <p>通过声明比实际写入更多的 Content-Length，再提前关闭响应体，
     * 让客户端读到“不完整的响应体”，等价于服务端连接中断；这样
     * {@link SpringAiChatCompletionAdapter} 会先看到首个 chunk，再收到错误。
     */
    private static void respondFirstChunkThenAbort(HttpExchange exchange) throws IOException {
        drainRequest(exchange);
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 8192);
        OutputStream response = exchange.getResponseBody();
        // 写两个片段：Spring AI 1.1.8 的 OpenAiChatModel 内部用 buffer(2,1)
        // 让片段延迟一个元素下发，只写一个片段时首 chunk 可能还没到达下游就断连，
        // 会让“已发出增量”的前提不成立。两个片段确保首 chunk 一定先被下游收到。
        response.write(sseContentEvent("你"));
        response.write(sseContentEvent("好"));
        response.flush();
        sleepQuietly(300);
        try {
            response.close();
        } catch (IOException ignored) {
            // 定长响应体未写满就关闭时 JDK HttpServer 会抛 IOException，
            // 这正是要模拟的连接中断。
        } finally {
            exchange.close();
        }
    }

    private static byte[] sseContentEvent(String token) {
        String chunk = "{\"id\":\"chatcmpl-test\",\"object\":\"chat.completion.chunk\","
                + "\"created\":1,\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"content\":\"" + token + "\"},"
                + "\"finish_reason\":null}]}";
        return ("data: " + chunk + "\n\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sseStopEvent() {
        String stop = "{\"id\":\"chatcmpl-test\",\"object\":\"chat.completion.chunk\","
                + "\"created\":1,\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                + "\"delta\":{},\"finish_reason\":\"stop\"}]}";
        return ("data: " + stop + "\n\n").getBytes(StandardCharsets.UTF_8);
    }

    private static void drainRequest(HttpExchange exchange) throws IOException {
        try (InputStream request = exchange.getRequestBody()) {
            request.transferTo(OutputStream.nullOutputStream());
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static BizException captureBizException(Executable executable) {
        try {
            executable.execute();
            return null;
        } catch (BizException e) {
            return e;
        } catch (Throwable e) {
            throw new AssertionError("期望 BizException，实际抛出 " + e.getClass().getName(), e);
        }
    }
}
