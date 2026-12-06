package com.localmind.ai.chat;

import com.localmind.ai.agent.ToolContext;
import com.localmind.ai.agent.ToolRegistry;
import com.localmind.ai.budget.AiBudgetService;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.usage.TokenUsage;
import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.metrics.AiMetrics;
import com.localmind.ai.rag.AnswerGuard;
import com.localmind.ai.rag.Citation;
import com.localmind.ai.rag.RetrievalResult;
import com.localmind.ai.rag.RetrieverService;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * AI 对话编排服务（AI-22）。
 *
 * <p>一次提问的完整链路：参数校验 → 限流 → 会话归属/新建 → 知识库检索 →
 * 拒答判断 → 组装提示词 → 流式生成 → 落库与记忆写入。所有异常都转换为
 * {@code error} 事件推给前端，不把框架异常抛给 SSE 容器；参数、限流、归属
 * 这类“订阅前”的错误则以 {@code Flux.error} 返回，由全局异常处理或 SSE
 * 错误事件消费。
 */
@Service
public class ChatService {

    /** 单用户每分钟最多提问次数。 */
    static final int RATE_LIMIT_PER_MINUTE = 10;
    /** 限流 Redis key 前缀，完整 key 为 {@code ai:chat:rate:{userId}}。 */
    static final String RATE_LIMIT_KEY_PREFIX = "ai:chat:rate:";
    /** 限流窗口秒数。 */
    static final long RATE_LIMIT_TTL_SECONDS = 60L;
    /** 会话标题最大长度。 */
    static final int TITLE_MAX_LENGTH = 30;
    /** 进入提示词的最近历史条数。 */
    static final int MEMORY_RECENT_LIMIT = 20;
    /** 提示词中保留的最大历史轮数。 */
    static final int HISTORY_PROMPT_MAX_TURNS = 10;

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final Guardrail guardrail;
    private final ChatPersistenceService persistenceService;
    private final AiBudgetService budgetService;
    private final RetrieverService retrieverService;
    private final AnswerGuard answerGuard;
    private final PromptBuilder promptBuilder;
    private final ConversationMemory memory;
    private final ChatCompletionPort chatCompletionPort;
    private final ToolRegistry toolRegistry;
    private final StringRedisTemplate redisTemplate;
    private final AiMetrics aiMetrics;
    private final UsageExtractor usageExtractor;
    private final String model;

    public ChatService(Guardrail guardrail,
                       ChatPersistenceService persistenceService,
                       AiBudgetService budgetService,
                       RetrieverService retrieverService,
                       AnswerGuard answerGuard,
                       PromptBuilder promptBuilder,
                       ConversationMemory memory,
                       ChatCompletionPort chatCompletionPort,
                       ToolRegistry toolRegistry,
                       StringRedisTemplate redisTemplate,
                       AiProperties properties,
                       AiMetrics aiMetrics,
                       UsageExtractor usageExtractor) {
        this.guardrail = guardrail;
        this.persistenceService = persistenceService;
        this.budgetService = budgetService;
        this.retrieverService = retrieverService;
        this.answerGuard = answerGuard;
        this.promptBuilder = promptBuilder;
        this.memory = memory;
        this.chatCompletionPort = chatCompletionPort;
        this.toolRegistry = toolRegistry;
        this.redisTemplate = redisTemplate;
        this.aiMetrics = aiMetrics == null ? new AiMetrics(null) : aiMetrics;
        this.usageExtractor = usageExtractor;
        this.model = ChatClientConfig.resolveModel(properties);
    }

    /**
     * 处理一次流式提问。
     *
     * @param userId  当前用户
     * @param request 会话 ID（可空）、店铺 ID（可空）与问题
     * @return 事件流；参数/限流错误在订阅前以 {@code Flux.error} 返回
     */
    public Flux<ChatEvent> chat(Long userId, ChatRequest request) {
        String question;
        try {
            if (userId == null) {
                throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
            }
            if (request == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "请求不能为空");
            }
            question = guardrail.validate(request.question());
        } catch (BizException e) {
            return Flux.error(e);
        }
        if (question == null || question.isBlank()) {
            return Flux.error(new BizException(ErrorCode.PARAM_INVALID, "问题不能为空"));
        }
        if (!acquireRateLimit(userId)) {
            return Flux.error(new BizException(ErrorCode.TOO_MANY_REQUESTS, "提问过于频繁，请稍后再试"));
        }
        return Flux.defer(() -> startChat(userId, request.shopId(), request.conversationId(), question));
    }

    private Flux<ChatEvent> startChat(Long userId, Long shopId, Long conversationId, String question) {
        aiMetrics.recordChatRequest();
        AiConversation conversation;
        RetrievalResult retrieval;
        try {
            conversation = resolveConversation(userId, shopId, conversationId, question);
            retrieval = retrieverService.retrieve(shopId, question);
            if (retrieval == null) {
                retrieval = new RetrievalResult(List.of(), List.of(), true,
                        AnswerGuard.REASON_NO_EVIDENCE);
            }
        } catch (BizException e) {
            return Flux.error(e);
        }
        if (retrieval.refused()) {
            List<Object> tools = resolveTools(conversation);
            if (tools.isEmpty()) {
                return refusal(conversation, question, retrieval);
            }
            // 知识库无证据但存在工具时走工具通道：模型只能查实时数据，查不到就拒答。
            try {
                budgetService.ensureBudget();
            } catch (BizException e) {
                return Flux.error(e);
            }
            return streamToolAnswer(conversation, question, tools);
        }
        // 只有真正要调用 LLM 的分支才检查预算；拒答不消耗 token，也不受预算拦截。
        try {
            budgetService.ensureBudget();
        } catch (BizException e) {
            return Flux.error(e);
        }
        return streamAnswer(conversation, question, retrieval);
    }

    private AiConversation resolveConversation(Long userId, Long shopId, Long conversationId,
                                               String question) {
        if (conversationId != null) {
            return persistenceService.requireOwnedConversation(conversationId, userId);
        }
        return persistenceService.createConversation(userId, shopId, buildTitle(question));
    }

    /**
     * 拒答路径：不发 delta，直接以 refusal 文案落库并结束。
     *
     * <p>不调用模型，因此既不检查预算也不扣 token。
     */
    private Flux<ChatEvent> refusal(AiConversation conversation, String question,
                                    RetrievalResult retrieval) {
        Long conversationId = conversation.getId();
        String answer = answerGuard == null ? AnswerGuard.REFUSAL_MESSAGE : answerGuard.refusalMessage();
        List<Citation> citations = retrieval.citations();
        try {
            persistenceService.saveUserMessage(conversationId, question);
            AiMessage assistantMessage = persistenceService.saveAssistantMessage(
                    conversationId, answer, citations, 0);
            persistenceService.touchConversation(conversation);
            log.info("AI 会话 {} 触发拒答，原因 {}", conversationId, retrieval.refusalReason());
            return Flux.just(
                    ChatEvent.refusal(answer, conversationId, assistantMessage.getId(),
                            citations, retrieval.refusalReason()),
                    ChatEvent.done(conversationId, assistantMessage.getId(), citations));
        } catch (RuntimeException e) {
            log.error("拒答消息落库失败, conversationId={}", conversationId, e);
            return Flux.error(e);
        }
    }

    private Flux<ChatEvent> streamAnswer(AiConversation conversation, String question,
                                         RetrievalResult retrieval) {
        String systemPrompt = promptBuilder.systemPrompt();
        String userPrompt = buildUserPrompt(conversation.getId(), question, retrieval);
        return streamModel(conversation, question, systemPrompt, userPrompt, retrieval.citations());
    }

    /**
     * 工具通道：知识库没有证据时，允许模型只通过工具回答实时问题。
     *
     * <p>与 RAG 通道共用落库与预算逻辑；引用为空，提示词明确要求「工具给不出答案
     * 就拒答、不得编造」，避免模型把知识库缺失当成自由发挥的许可。
     *
     * @param conversation 会话
     * @param question     用户问题
     * @param tools        已装配的工具
     * @return 事件流
     */
    private Flux<ChatEvent> streamToolAnswer(AiConversation conversation, String question,
                                             List<Object> tools) {
        String base = promptBuilder.systemPrompt();
        String refusalText = answerGuard == null ? AnswerGuard.REFUSAL_MESSAGE : answerGuard.refusalMessage();
        String systemPrompt = (base == null ? "" : base)
                + "\n当前知识库没有与该问题直接相关的资料。你只能通过工具查询实时数据；"
                + "如果工具无法给出答案，直接回复：" + refusalText + "。不要编造任何事实。";
        RetrievalResult empty = new RetrievalResult(List.of(), List.of(), true,
                AnswerGuard.REASON_NO_EVIDENCE);
        String userPrompt = buildUserPrompt(conversation.getId(), question, empty);
        return streamModel(conversation, question, systemPrompt, userPrompt, List.of(), tools);
    }

    private Flux<ChatEvent> streamModel(AiConversation conversation, String question,
                                        String systemPrompt, String userPrompt,
                                        List<Citation> citations) {
        return streamModel(conversation, question, systemPrompt, userPrompt, citations,
                resolveTools(conversation));
    }

    private Flux<ChatEvent> streamModel(AiConversation conversation, String question,
                                        String systemPrompt, String userPrompt,
                                        List<Citation> citations, List<Object> tools) {
        Long conversationId = conversation.getId();
        try {
            persistenceService.saveUserMessage(conversationId, question);
        } catch (RuntimeException e) {
            log.error("用户消息落库失败, conversationId={}", conversationId, e);
            return Flux.error(e);
        }
        String promptForEstimate = (systemPrompt == null ? "" : systemPrompt) + "\n" + userPrompt;
        long startedAt = System.nanoTime();
        AtomicBoolean firstToken = new AtomicBoolean(false);
        AtomicReference<StringBuilder> buffer = new AtomicReference<>(new StringBuilder());
        AtomicReference<TokenUsage> streamedUsage = new AtomicReference<>();

        return chatCompletionPort.streamChunks(systemPrompt, userPrompt, tools)
                // usage-only chunk 通常没有文本，必须先取 usage 再过滤空内容。
                .doOnNext(chunk -> {
                    if (chunk != null && chunk.usage() != null && !chunk.usage().isEmpty()) {
                        streamedUsage.set(chunk.usage());
                    }
                })
                .filter(chunk -> chunk != null && chunk.content() != null && !chunk.content().isEmpty())
                .doOnNext(chunk -> {
                    if (firstToken.compareAndSet(false, true)) {
                        aiMetrics.recordFirstToken(System.nanoTime() - startedAt);
                    }
                })
                .map(chunk -> {
                    buffer.get().append(chunk.content());
                    return ChatEvent.delta(chunk.content(), conversationId);
                })
                .concatWith(Flux.defer(() -> complete(conversation, question,
                        buffer.get().toString(), citations, startedAt, promptForEstimate,
                        streamedUsage.get())))
                .onErrorResume(e -> Flux.just(errorEvent(conversationId, e)));
    }

    /**
     * 按当前会话的用户/店铺装配工具。
     *
     * <p>单轮工具调用次数沿用 Spring AI 默认上限（≤5 次），整轮总超时 30 秒由
     * {@link SpringAiChatCompletionAdapter} 控制；工具装配失败时降级为无工具对话，
     * 不能因为 Agent 能力影响普通问答。
     */
    private List<Object> resolveTools(AiConversation conversation) {
        try {
            return toolRegistry.toolsFor(new ToolContext(conversation.getUserId(), conversation.getShopId()));
        } catch (RuntimeException e) {
            log.warn("AI 工具装配失败，降级为无工具对话, conversationId={}", conversation.getId(), e);
            return List.of();
        }
    }

    /**
     * 流正常结束后落库回答、真实 usage，刷新会话、累加预算并写入短期记忆。
     */
    private Flux<ChatEvent> complete(AiConversation conversation, String question, String answer,
                                     List<Citation> citations, long startedAt, String promptText,
                                     TokenUsage streamedUsage) {
        Long conversationId = conversation.getId();
        int latencyMs = elapsedMillis(startedAt);
        TokenUsage usage = usageExtractor.resolve(streamedUsage, promptText, answer);
        aiMetrics.recordTokens((long) usage.totalTokens());
        try {
            AiMessage assistantMessage = persistenceService.saveAssistantMessage(
                    conversationId, answer, citations, latencyMs);
            persistenceService.recordUsage(conversation.getUserId(), conversationId, model,
                    usage, latencyMs, BigDecimal.ZERO);
            budgetService.addTokens(usage);
            persistenceService.touchConversation(conversation);
            memory.append(conversationId, question, answer);
            return Flux.just(ChatEvent.done(conversationId, assistantMessage.getId(), citations));
        } catch (RuntimeException e) {
            log.error("AI 回答落库失败, conversationId={}", conversationId, e);
            return Flux.just(ChatEvent.error("回答已生成但保存失败，请重试", conversationId));
        }
    }

    private ChatEvent errorEvent(Long conversationId, Throwable throwable) {
        String message = SpringAiChatCompletionAdapter.MESSAGE_UNAVAILABLE;
        if (throwable instanceof BizException bizException) {
            message = bizException.getMessage();
        } else if (throwable.getCause() instanceof BizException bizException) {
            message = bizException.getMessage();
        } else if (throwable instanceof TimeoutException
                || throwable.getCause() instanceof TimeoutException) {
            message = SpringAiChatCompletionAdapter.MESSAGE_TIMEOUT;
        }
        log.error("AI 流式对话失败, conversationId={}", conversationId, throwable);
        return ChatEvent.error(message, conversationId);
    }

    /**
     * 把最近历史拼在检索提示词之前；端口只有 system/user 两个槽位，
     * 因此历史只能折叠进 user 提示词。
     */
    private String buildUserPrompt(Long conversationId, String question, RetrievalResult retrieval) {
        List<ChatTurn> history = promptBuilder.trimHistory(
                memory.recent(conversationId, MEMORY_RECENT_LIMIT), HISTORY_PROMPT_MAX_TURNS);
        StringBuilder prompt = new StringBuilder();
        if (history != null && !history.isEmpty()) {
            prompt.append("历史对话（仅供理解上下文，事实依据仍以资料为准）：\n");
            for (ChatTurn turn : history) {
                if (turn == null || turn.content() == null || turn.content().isBlank()) {
                    continue;
                }
                prompt.append(ChatTurn.ROLE_ASSISTANT.equals(turn.role()) ? "助手" : "用户")
                        .append("：")
                        .append(turn.content().strip())
                        .append('\n');
            }
            prompt.append('\n');
        }
        prompt.append(promptBuilder.userPrompt(question, retrieval.chunks()));
        return prompt.toString();
    }

    /**
     * Redis 固定窗口限流：首次自增时设置 60 秒过期，超过阈值拒绝。
     *
     * @return true 表示放行；Redis 不可用时降级放行，避免对话整体不可用
     */
    private boolean acquireRateLimit(Long userId) {
        String key = RATE_LIMIT_KEY_PREFIX + userId;
        try {
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redisTemplate.expire(key, Duration.ofSeconds(RATE_LIMIT_TTL_SECONDS));
            }
            return count == null || count <= RATE_LIMIT_PER_MINUTE;
        } catch (RuntimeException e) {
            log.warn("AI 限流检查失败，放行本次请求: {}", e.getMessage());
            return true;
        }
    }

    private static String buildTitle(String question) {
        String value = question.strip();
        return value.length() <= TITLE_MAX_LENGTH ? value : value.substring(0, TITLE_MAX_LENGTH);
    }

    private static int elapsedMillis(long startedAt) {
        long elapsed = (System.nanoTime() - startedAt) / 1_000_000L;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, elapsed));
    }
}
