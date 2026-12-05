package com.localmind.ai.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * AI 域 Micrometer 指标（AI-35）。
 *
 * <p>指标口径：
 * <ul>
 *   <li>{@value #CHAT_REQUESTS}：进入对话编排的请求数（含拒答）；</li>
 *   <li>{@value #CHAT_FIRST_TOKEN}：从开始检索/生成到首个 token 的耗时（TTFT）；</li>
 *   <li>{@value #CHAT_TOKENS}：按字符估算的输入 + 输出 token 总量；</li>
 *   <li>{@value #TOOL_CALLS}：工具调用次数，标签 {@code success=true/false}。</li>
 * </ul>
 *
 * <p>构造器注入 {@link MeterRegistry}；为 {@code null} 时所有方法退化为空操作，
 * 便于不启动 Spring 的单元测试与未引入 Actuator 的裁剪场景。Bean 由 Spring 创建时
 * 若容器中没有注册表，应用启动会失败——这是有意的：bootstrap 已引入 Actuator。
 */
@Component
public class AiMetrics {

    public static final String CHAT_REQUESTS = "ai.chat.requests";
    public static final String CHAT_FIRST_TOKEN = "ai.chat.first_token";
    public static final String CHAT_TOKENS = "ai.chat.tokens";
    public static final String TOOL_CALLS = "ai.tool.calls";

    /** 工具调用结果标签名。 */
    public static final String TAG_SUCCESS = "success";

    private final Counter chatRequests;
    private final Timer firstToken;
    private final Counter chatTokens;
    private final Counter toolCallsSuccess;
    private final Counter toolCallsFailure;

    public AiMetrics(MeterRegistry registry) {
        if (registry == null) {
            this.chatRequests = null;
            this.firstToken = null;
            this.chatTokens = null;
            this.toolCallsSuccess = null;
            this.toolCallsFailure = null;
        } else {
            this.chatRequests = Counter.builder(CHAT_REQUESTS)
                    .description("AI 对话请求数（含拒答）")
                    .register(registry);
            this.firstToken = Timer.builder(CHAT_FIRST_TOKEN)
                    .description("AI 对话首 token 耗时（TTFT）")
                    .register(registry);
            this.chatTokens = Counter.builder(CHAT_TOKENS)
                    .description("AI 对话估算 token 总量")
                    .register(registry);
            this.toolCallsSuccess = Counter.builder(TOOL_CALLS)
                    .description("AI 工具调用次数")
                    .tag(TAG_SUCCESS, "true")
                    .register(registry);
            this.toolCallsFailure = Counter.builder(TOOL_CALLS)
                    .description("AI 工具调用次数")
                    .tag(TAG_SUCCESS, "false")
                    .register(registry);
        }
    }

    /** 记录一次进入编排的对话请求。 */
    public void recordChatRequest() {
        if (chatRequests != null) {
            chatRequests.increment();
        }
    }

    /**
     * 记录首 token 耗时。
     *
     * @param nanos 从开始处理到首个 token 的纳秒数
     */
    public void recordFirstToken(long nanos) {
        if (firstToken != null && nanos >= 0) {
            firstToken.record(nanos, TimeUnit.NANOSECONDS);
        }
    }

    /**
     * 记录一次对话的估算 token 总量。
     *
     * @param tokens 输入 + 输出估算值，非正数忽略
     */
    public void recordTokens(long tokens) {
        if (chatTokens != null && tokens > 0) {
            chatTokens.increment(tokens);
        }
    }

    /**
     * 记录一次工具调用结果。
     *
     * @param success 是否成功
     */
    public void recordToolCall(boolean success) {
        Counter counter = success ? toolCallsSuccess : toolCallsFailure;
        if (counter != null) {
            counter.increment();
        }
    }
}
