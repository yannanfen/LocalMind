package com.localmind.ai.chat;

import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.net.SocketException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import reactor.core.publisher.Flux;
import reactor.util.retry.Retry;

/**
 * 基于 Spring AI {@link ChatClient} 的对话补全实现（AI-25）。
 *
 * <p>把下游可能抛出的技术异常统一收敛为 {@link BizException}，这样
 * {@link ChatService} 只需要读取业务错误码与中文文案，再以 {@code error}
 * 事件推给前端，不会把 WebClient / RestClient 的堆栈细节暴露给用户。
 *
 * <p>工具调用（AI-30）：仅当 {@code tools} 非空时才向 Spring AI 注册工具；
 * 单轮工具调用次数沿用 Spring AI 默认上限（≤5 次）。
 *
 * <p><b>超时（VR-11）</b>：连接与读取统一使用 {@code localmind.ai.chat.timeout}
 * （默认 {@value #DEFAULT_TIMEOUT_SECONDS} 秒，可由配置覆盖）。Reactor 的
 * {@code timeout} 覆盖“建立连接 + 等待首字节 + 相邻片段间隔”的等待窗口，
 * 任一环节超过阈值即映射为 {@link BizException}(INTERNAL, "AI 响应超时，请重试")。
 *
 * <p><b>重试（VR-11）</b>：最多重试 1 次、固定退避 500ms，且只在
 * “尚未向下游发出任何片段”时执行（{@code firstChunkEmitted}）。可重试的错误仅限
 * 5xx、连接重置/中断与首字节前的超时；一旦已经发出增量，后续失败直接以
 * {@code error} 结束，避免把同一段文本重复推给客户端。4xx 一律不重试：
 * 401 映射鉴权失败、429 映射限流、402（或响应体提示余额不足）映射预算不足。
 */
@Component
public class SpringAiChatCompletionAdapter implements ChatCompletionPort {

    /** 默认超时秒数，对应 {@code localmind.ai.chat.timeout} 的默认值。 */
    static final long DEFAULT_TIMEOUT_SECONDS = 60L;

    /** 默认超时时间。 */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS);

    /** 重试退避时间：仅重试一次，固定 500ms（等价于指数退避的首档）。 */
    static final Duration RETRY_BACKOFF = Duration.ofMillis(500);

    /** 最多重试次数；1 表示首次失败后再试一次。 */
    static final int MAX_RETRIES = 1;

    static final String MESSAGE_TIMEOUT = "AI 响应超时，请重试";
    static final String MESSAGE_UNAVAILABLE = "AI 服务暂时不可用，请稍后再试";
    static final String MESSAGE_UNAUTHORIZED = "AI 服务鉴权失败，请检查 Key";
    static final String MESSAGE_RATE_LIMITED = "AI 服务限流，请稍后再试";
    static final String MESSAGE_BUDGET_EXHAUSTED = "AI 预算不足";

    /** 异常消息以 HTTP 状态码开头时的兜底解析（如 "429 Too Many Requests: ..."）。 */
    private static final Pattern LEADING_STATUS = Pattern.compile("^(\\d{3})\\b");

    /** 异常链路最大遍历深度，避免环形 cause。 */
    private static final int MAX_CAUSE_DEPTH = 8;

    private static final Logger log = LoggerFactory.getLogger(SpringAiChatCompletionAdapter.class);

    private final ChatClient chatClient;
    private final Duration timeout;
    private final UsageExtractor usageExtractor;

    /**
     * @param chatClient     由 {@link ChatClientConfig#chatClient} 提供的客户端
     * @param properties     AI 域配置，用于读取 {@code localmind.ai.chat.timeout}
     * @param usageExtractor 从每个 chunk 的 metadata 中提取真实 token 用量
     */
    public SpringAiChatCompletionAdapter(ChatClient chatClient, AiProperties properties,
                                         UsageExtractor usageExtractor) {
        this.chatClient = chatClient;
        this.usageExtractor = usageExtractor;
        AiProperties.Chat chat = properties == null ? null : properties.getChat();
        this.timeout = chat != null && chat.getTimeout() != null
                ? chat.getTimeout() : DEFAULT_TIMEOUT;
    }

    @Override
    public Flux<ChatStreamChunk> streamChunks(String systemPrompt, String userPrompt, List<Object> tools) {
        // 是否已经向下游发出过片段；一旦为 true，任何失败都直接抛错，绝不重试。
        AtomicBoolean firstChunkEmitted = new AtomicBoolean(false);

        // defer 保证每次订阅（含重试）都重新构造请求，而不是复用上一次的流。
        Flux<ChatStreamChunk> attempt = Flux.defer(() -> {
            ChatClient.ChatClientRequestSpec request = chatClient.prompt()
                    .system(systemPrompt == null ? "" : systemPrompt)
                    .user(userPrompt == null ? "" : userPrompt);
            if (tools != null && !tools.isEmpty()) {
                request = request.tools(tools.toArray());
            }
            return request.stream()
                    .chatResponse()
                    .timeout(timeout)
                    .map(response -> new ChatStreamChunk(
                            extractText(response), usageExtractor.fromResponse(response)))
                    .doOnNext(chunk -> firstChunkEmitted.set(true));
        });

        return attempt
                .retryWhen(Retry.fixedDelay(MAX_RETRIES, RETRY_BACKOFF)
                        .filter(error -> !firstChunkEmitted.get() && isRetryable(error))
                        .doBeforeRetry(signal -> log.warn(
                                "AI 流式调用失败，{}ms 后重试一次: {}",
                                RETRY_BACKOFF.toMillis(), signal.failure().toString()))
                        .onRetryExhaustedThrow((spec, signal) -> signal.failure()))
                .onErrorMap(this::mapException);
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
     * 判断异常是否值得再试一次。
     *
     * <p>只在 5xx、首字节前超时、连接重置/中断时返回 {@code true}；
     * 4xx（401/402/429 等）与无法识别的错误一律不重试。
     */
    private static boolean isRetryable(Throwable throwable) {
        int status = statusOf(throwable);
        if (status >= 400) {
            return status >= 500;
        }
        return isTimeout(throwable) || isConnectionFailure(throwable);
    }

    /**
     * 判断异常链路中是否包含超时（包括 Reactor 超时与 Netty 读超时）。
     */
    private static boolean isTimeout(Throwable throwable) {
        int depth = 0;
        for (Throwable current = throwable; current != null && depth < MAX_CAUSE_DEPTH;
             current = current.getCause(), depth++) {
            if (current instanceof TimeoutException) {
                return true;
            }
            if (current.getClass().getSimpleName().contains("TimeoutException")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断异常链路中是否包含连接重置、连接中断或响应体提前关闭。
     */
    private static boolean isConnectionFailure(Throwable throwable) {
        int depth = 0;
        for (Throwable current = throwable; current != null && depth < MAX_CAUSE_DEPTH;
             current = current.getCause(), depth++) {
            if (current instanceof SocketException) {
                return true;
            }
            String simpleName = current.getClass().getSimpleName();
            if (simpleName.contains("PrematureClose") || simpleName.contains("AbortedException")) {
                return true;
            }
            String message = current.getMessage() == null
                    ? "" : current.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("connection reset")
                    || message.contains("prematurely closed")
                    || message.contains("broken pipe")
                    || message.contains("connection aborted")
                    || message.contains("connection was aborted")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从异常链路中读取 HTTP 状态码；不是 HTTP 响应异常时返回 0。
     */
    private static int statusOf(Throwable throwable) {
        int depth = 0;
        for (Throwable current = throwable; current != null && depth < MAX_CAUSE_DEPTH;
             current = current.getCause(), depth++) {
            if (current instanceof RestClientResponseException responseException) {
                return responseException.getStatusCode().value();
            }
            Integer parsed = parseLeadingStatus(current.getMessage());
            if (parsed != null) {
                return parsed;
            }
        }
        return 0;
    }

    /**
     * 兜底解析形如 {@code "429 Too Many Requests: ..."} 的消息；非 HTTP 错误返回 {@code null}。
     */
    private static Integer parseLeadingStatus(String message) {
        if (message == null) {
            return null;
        }
        Matcher matcher = LEADING_STATUS.matcher(message.stripLeading());
        if (!matcher.find()) {
            return null;
        }
        int status = Integer.parseInt(matcher.group(1));
        return status >= 400 && status < 600 ? status : null;
    }

    /**
     * 读取异常链路中 HTTP 响应体的文本，用于识别“余额不足”等业务语义。
     */
    private static String responseBodyOf(Throwable throwable) {
        int depth = 0;
        for (Throwable current = throwable; current != null && depth < MAX_CAUSE_DEPTH;
             current = current.getCause(), depth++) {
            if (current instanceof RestClientResponseException responseException) {
                String body = responseException.getResponseBodyAsString();
                return body == null ? "" : body;
            }
        }
        return "";
    }

    /**
     * 判断 429/402 响应是否由余额不足导致（DeepSeek 会返回 "Insufficient Balance"）。
     */
    private static boolean isBudgetExhausted(Throwable throwable) {
        String body = responseBodyOf(throwable).toLowerCase(Locale.ROOT);
        return body.contains("insufficient")
                || body.contains("balance")
                || body.contains("余额");
    }

    /**
     * 将底层异常映射为业务异常，已是 {@link BizException} 的原样返回。
     *
     * <p>映射顺序：业务异常 → 超时 → HTTP 状态码 → 兜底不可用。
     *
     * @param throwable 下游异常
     * @return 业务异常
     */
    BizException mapException(Throwable throwable) {
        if (throwable instanceof BizException bizException) {
            return bizException;
        }
        int status = statusOf(throwable);
        if (status == 401) {
            log.warn("AI 服务鉴权失败: {}", throwable.getMessage());
            return new BizException(ErrorCode.INTERNAL, MESSAGE_UNAUTHORIZED);
        }
        if (status == 402) {
            log.warn("AI 预算不足: {}", throwable.getMessage());
            return new BizException(ErrorCode.TOO_MANY_REQUESTS, MESSAGE_BUDGET_EXHAUSTED);
        }
        if (status == 429) {
            if (isBudgetExhausted(throwable)) {
                log.warn("AI 预算不足: {}", throwable.getMessage());
                return new BizException(ErrorCode.TOO_MANY_REQUESTS, MESSAGE_BUDGET_EXHAUSTED);
            }
            log.warn("AI 服务限流: {}", throwable.getMessage());
            return new BizException(ErrorCode.TOO_MANY_REQUESTS, MESSAGE_RATE_LIMITED);
        }
        if (isTimeout(throwable)) {
            log.warn("AI 流式响应超时: {}", throwable.getMessage());
            return new BizException(ErrorCode.INTERNAL, MESSAGE_TIMEOUT);
        }
        if (status >= 400 || throwable instanceof RestClientException) {
            log.warn("AI 服务返回异常(status={}): {}", status, throwable.getMessage());
            return new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
        }
        log.error("AI 流式响应失败", throwable);
        return new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
    }
}
