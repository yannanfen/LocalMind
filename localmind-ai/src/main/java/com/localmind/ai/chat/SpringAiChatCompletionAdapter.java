package com.localmind.ai.chat;

import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;

/**
 * 基于 Spring AI {@link ChatClient} 的对话补全实现（AI-25）。
 *
 * <p>把下游可能抛出的技术异常统一收敛为 {@link BizException}，这样
 * {@link ChatService} 只需要读取业务错误码与中文文案，再以 {@code error}
 * 事件推给前端，不会把 WebClient / RestClient 的堆栈细节暴露给用户。
 *
 * <p>工具调用（AI-30）：仅当 {@code tools} 非空时才向 Spring AI 注册工具；
 * 单轮工具调用次数沿用 Spring AI 默认上限（≤5 次），整轮仍受 {@link #DEFAULT_TIMEOUT}
 * 的 30 秒总超时约束。
 */
@Component
public class SpringAiChatCompletionAdapter implements ChatCompletionPort {

    /** 默认超时时间，与 {@code localmind.ai.provider.timeout} 的默认值保持一致。 */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    static final String MESSAGE_TIMEOUT = "AI 响应超时，请重试";
    static final String MESSAGE_UNAVAILABLE = "AI 服务暂时不可用，请稍后再试";

    private static final Logger log = LoggerFactory.getLogger(SpringAiChatCompletionAdapter.class);

    private final ChatClient chatClient;
    private final Duration timeout;
    private final UsageExtractor usageExtractor;

    /**
     * @param chatClient     由 {@link ChatClientConfig#chatClient} 提供的客户端
     * @param properties     AI 域配置，用于读取 provider 超时时间
     * @param usageExtractor 从每个 chunk 的 metadata 中提取真实 token 用量
     */
    public SpringAiChatCompletionAdapter(ChatClient chatClient, AiProperties properties,
                                         UsageExtractor usageExtractor) {
        this.chatClient = chatClient;
        this.usageExtractor = usageExtractor;
        AiProperties.Provider provider = properties == null ? null : properties.getProvider();
        this.timeout = provider != null && provider.getTimeout() != null
                ? provider.getTimeout() : DEFAULT_TIMEOUT;
    }

    @Override
    public Flux<ChatStreamChunk> streamChunks(String systemPrompt, String userPrompt, List<Object> tools) {
        ChatClient.ChatClientRequestSpec request = chatClient.prompt()
                .system(systemPrompt == null ? "" : systemPrompt)
                .user(userPrompt == null ? "" : userPrompt);
        if (tools != null && !tools.isEmpty()) {
            request = request.tools(tools.toArray());
        }
        return request.stream()
                .chatResponse()
                .timeout(timeout)
                .onErrorMap(this::mapException)
                .map(response -> new ChatStreamChunk(
                        extractText(response), usageExtractor.fromResponse(response)));
    }

    /**
     * 读取片段文本；usage-only 片段没有 generation，文本返回 {@code null}。
     */
    private static String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return null;
        }
        return response.getResult().getOutput().getText();
    }

    /**
     * 将底层异常映射为业务异常，已是 {@link BizException} 的原样返回。
     *
     * @param throwable 下游异常
     * @return 业务异常
     */
    BizException mapException(Throwable throwable) {
        if (throwable instanceof BizException bizException) {
            return bizException;
        }
        if (throwable instanceof TimeoutException
                || throwable.getCause() instanceof TimeoutException) {
            log.warn("AI 流式响应超时: {}", throwable.getMessage());
            return new BizException(ErrorCode.INTERNAL, MESSAGE_TIMEOUT);
        }
        if (throwable instanceof WebClientResponseException
                || throwable instanceof RestClientException) {
            log.warn("AI 服务返回异常: {}", throwable.getMessage());
            return new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
        }
        log.error("AI 流式响应失败", throwable);
        return new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
    }
}
