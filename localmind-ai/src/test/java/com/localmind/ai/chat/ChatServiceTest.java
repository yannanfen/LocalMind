package com.localmind.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.localmind.ai.agent.ToolContext;
import com.localmind.ai.agent.ToolRegistry;
import com.localmind.ai.budget.AiBudgetService;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.usage.TokenUsage;
import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.retrieval.ScoredChunk;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import reactor.core.publisher.Flux;

/**
 * {@link ChatService} 单元测试（AI-26）。
 *
 * <p>不启动 Spring、不联网：限流用 mock 的 {@link StringRedisTemplate}，
 * 模型输出用 {@link ChatCompletionPort} 返回的 Flux 精确控制。
 */
@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long SHOP_ID = 9L;
    private static final Long CONVERSATION_ID = 100L;
    private static final Long USER_MESSAGE_ID = 201L;
    private static final Long ASSISTANT_MESSAGE_ID = 202L;
    private static final String QUESTION = "如何退款";

    @Mock
    private Guardrail guardrail;
    @Mock
    private ChatPersistenceService persistenceService;
    @Mock
    private AiBudgetService budgetService;
    @Mock
    private RetrieverService retrieverService;
    @Mock
    private AnswerGuard answerGuard;
    @Mock
    private PromptBuilder promptBuilder;
    @Mock
    private ConversationMemory memory;
    @Mock
    private ChatCompletionPort chatCompletionPort;
    @Mock
    private ToolRegistry toolRegistry;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private UsageExtractor usageExtractor;

    private ChatService chatService;

    @BeforeEach
    void setUp() {
        AiProperties properties = new AiProperties();
        properties.getProvider().setModel("deepseek-chat");
        chatService = new ChatService(guardrail, persistenceService, budgetService, retrieverService,
                answerGuard, promptBuilder, memory, chatCompletionPort, toolRegistry, redisTemplate,
                properties, new AiMetrics(null), usageExtractor);

        lenient().when(toolRegistry.toolsFor(any(ToolContext.class))).thenReturn(List.of());
        lenient().when(guardrail.validate(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(answerGuard.refusalMessage()).thenReturn(AnswerGuard.REFUSAL_MESSAGE);
        lenient().when(promptBuilder.systemPrompt()).thenReturn("SYS");
        lenient().when(promptBuilder.userPrompt(anyString(), anyList())).thenReturn("USER");
        lenient().when(promptBuilder.trimHistory(anyList(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(memory.recent(anyLong(), anyInt())).thenReturn(List.of());
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(valueOperations.increment(anyString())).thenReturn(1L);
        lenient().when(usageExtractor.resolve(any(), anyString(), anyString()))
                .thenReturn(TokenUsage.estimated(10, 5));
    }

    @Test
    void chatStreamsDeltasThenDoneAndPersists() {
        AiConversation conversation = conversation();
        when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation);
        when(retrieverService.retrieve(SHOP_ID, QUESTION)).thenReturn(answerableRetrieval());
        when(persistenceService.saveUserMessage(CONVERSATION_ID, QUESTION)).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID), eq("你好"), anyList(), anyInt()))
                .thenReturn(assistantMessage());
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("你"), ChatStreamChunk.text("好")));

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)));

        assertThat(events).extracting(ChatEvent::type)
                .containsExactly(ChatEvent.TYPE_DELTA, ChatEvent.TYPE_DELTA, ChatEvent.TYPE_DONE);
        assertThat(events.get(0).content()).isEqualTo("你");
        assertThat(events.get(1).content()).isEqualTo("好");
        ChatEvent done = events.get(2);
        assertThat(done.conversationId()).isEqualTo(CONVERSATION_ID);
        assertThat(done.messageId()).isEqualTo(ASSISTANT_MESSAGE_ID);
        assertThat(done.citations()).hasSize(1);

        ArgumentCaptor<String> titleCaptor = ArgumentCaptor.forClass(String.class);
        verify(persistenceService).createConversation(eq(USER_ID), eq(SHOP_ID), titleCaptor.capture());
        assertThat(titleCaptor.getValue()).isEqualTo(QUESTION);
        verify(persistenceService).touchConversation(conversation);
        ArgumentCaptor<TokenUsage> usageCaptor = ArgumentCaptor.forClass(TokenUsage.class);
        verify(persistenceService).recordUsage(eq(USER_ID), eq(CONVERSATION_ID), eq("deepseek-chat"),
                usageCaptor.capture(), anyInt(), any(BigDecimal.class));
        assertThat(usageCaptor.getValue().totalTokens()).isEqualTo(15);
        verify(budgetService).addTokens(usageCaptor.getValue());
        verify(memory).append(CONVERSATION_ID, QUESTION, "你好");
    }

    @Test
    void chatRefusalPersistsAndSkipsModelCall() {
        when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation());
        when(retrieverService.retrieve(SHOP_ID, "退款政策")).thenReturn(
                new RetrievalResult(List.of(), List.of(), true, AnswerGuard.REASON_NO_EVIDENCE));
        when(persistenceService.saveUserMessage(CONVERSATION_ID, "退款政策")).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID),
                eq(AnswerGuard.REFUSAL_MESSAGE), anyList(), eq(0))).thenReturn(assistantMessage());

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, "退款政策")));

        assertThat(events).extracting(ChatEvent::type)
                .containsExactly(ChatEvent.TYPE_REFUSAL, ChatEvent.TYPE_DONE);
        assertThat(events.get(0).content()).isEqualTo(AnswerGuard.REFUSAL_MESSAGE);
        assertThat(events.get(0).reason()).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);
        assertThat(events.get(0).messageId()).isEqualTo(ASSISTANT_MESSAGE_ID);
        verifyNoInteractions(chatCompletionPort);
        verify(budgetService, never()).ensureBudget();
        verify(budgetService, never()).addTokens(any());
        verify(persistenceService, never()).recordUsage(anyLong(), anyLong(), anyString(),
                any(TokenUsage.class), anyInt(), any(BigDecimal.class));
        verify(memory, never()).append(anyLong(), anyString(), anyString());
    }

    /**
     * VR-08：低于阈值的召回（LOW_CONFIDENCE）同样只走拒答，绝不调用模型端口。
     */
    @Test
    void chatLowConfidenceRefusalSkipsModelCall() {
        when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation());
        when(retrieverService.retrieve(SHOP_ID, "有没有会员卡")).thenReturn(
                new RetrievalResult(List.of(), List.of(), true, AnswerGuard.REASON_LOW_CONFIDENCE));
        when(persistenceService.saveUserMessage(CONVERSATION_ID, "有没有会员卡")).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID),
                eq(AnswerGuard.REFUSAL_MESSAGE), anyList(), eq(0))).thenReturn(assistantMessage());

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, "有没有会员卡")));

        assertThat(events).extracting(ChatEvent::type)
                .containsExactly(ChatEvent.TYPE_REFUSAL, ChatEvent.TYPE_DONE);
        assertThat(events.get(0).reason()).isEqualTo(AnswerGuard.REASON_LOW_CONFIDENCE);
        assertThat(events.get(0).content()).isEqualTo(AnswerGuard.REFUSAL_MESSAGE);
        verifyNoInteractions(chatCompletionPort);
        verify(memory, never()).append(anyLong(), anyString(), anyString());
    }

    /**
     * VR-07：回答落库时把引用列表（含分数）原样交给持久化层，供其序列化为 JSON。
     */
    @Test
    void chatPersistsCitationsIncludingScore() {
        Citation expected = new Citation(1L, 10L, "退款政策", "支持七天无理由退款",
                ScoredChunk.SOURCE_RRF, 0.9);
        ScoredChunk chunk = new ScoredChunk(1L, 10L, SHOP_ID, "退款政策", "支持七天无理由退款", 0, 0.9,
                ScoredChunk.SOURCE_RRF);
        when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation());
        when(retrieverService.retrieve(SHOP_ID, QUESTION)).thenReturn(
                new RetrievalResult(List.of(chunk), List.of(expected), false, null));
        when(persistenceService.saveUserMessage(CONVERSATION_ID, QUESTION)).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID), eq("你好"), anyList(), anyInt()))
                .thenReturn(assistantMessage());
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("你"), ChatStreamChunk.text("好")));

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Citation>> citationsCaptor = ArgumentCaptor.forClass(List.class);
        verify(persistenceService).saveAssistantMessage(eq(CONVERSATION_ID), eq("你好"),
                citationsCaptor.capture(), anyInt());
        assertThat(citationsCaptor.getValue()).containsExactly(expected);
        assertThat(citationsCaptor.getValue().get(0).score()).isEqualTo(0.9);
        assertThat(events.get(2).citations()).containsExactly(expected);
    }

    @Test
    void chatRejectsWhenBudgetExhaustedAndSkipsModelCall() {
        stubAnswerableFlow(QUESTION);
        doThrow(new BizException(ErrorCode.TOO_MANY_REQUESTS, "AI 预算已用尽，请稍后再试"))
                .when(budgetService).ensureBudget();

        Throwable error = catchThrowable(() -> chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)).blockLast(Duration.ofSeconds(5)));

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
        assertThat(error).hasMessage("AI 预算已用尽，请稍后再试");
        verifyNoInteractions(chatCompletionPort);
        verify(persistenceService, never()).saveUserMessage(anyLong(), anyString());
        verify(persistenceService, never()).recordUsage(anyLong(), anyLong(), anyString(),
                any(TokenUsage.class), anyInt(), any(BigDecimal.class));
        verify(budgetService, never()).addTokens(any());
    }

    @Test
    void chatRejectsTooManyRequests() {
        when(valueOperations.increment("ai:chat:rate:" + USER_ID)).thenReturn(11L);

        Throwable error = catchThrowable(() -> chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)).blockLast(Duration.ofSeconds(5)));

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
        assertThat(error).hasMessageContaining("提问过于频繁");
        verifyNoInteractions(retrieverService, persistenceService, chatCompletionPort);
    }

    @Test
    void chatEmitsTimeoutErrorEventWhenPortTimesOut() {
        stubAnswerableFlow(QUESTION);
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.error(new TimeoutException("timeout")));

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)));

        assertThat(events).extracting(ChatEvent::type).containsExactly(ChatEvent.TYPE_ERROR);
        assertThat(events.get(0).content()).isEqualTo("AI 响应超时，请重试");
        verify(persistenceService, never()).saveAssistantMessage(anyLong(), anyString(), anyList(), anyInt());
    }

    @Test
    void chatEmitsUnavailableErrorEventForUnexpectedFailure() {
        stubAnswerableFlow(QUESTION);
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.error(new IllegalStateException("boom")));

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, QUESTION)));

        assertThat(events).extracting(ChatEvent::type).containsExactly(ChatEvent.TYPE_ERROR);
        assertThat(events.get(0).content()).isEqualTo("AI 服务暂时不可用，请稍后再试");
    }

    @Test
    void chatRejectsConversationOfAnotherOwner() {
        Long foreignConversationId = 55L;
        when(persistenceService.requireOwnedConversation(foreignConversationId, USER_ID))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "会话不存在"));

        Throwable error = catchThrowable(() -> chatService.chat(USER_ID,
                new ChatRequest(foreignConversationId, SHOP_ID, QUESTION)).blockLast(Duration.ofSeconds(5)));

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(error).hasMessage("会话不存在");
        verifyNoInteractions(retrieverService);
        verify(persistenceService, never()).createConversation(anyLong(), anyLong(), anyString());
    }

    @Test
    void chatCreatesConversationWithFirst30CharsAsTitle() {
        String longQuestion = "问".repeat(40);
        stubAnswerableFlow(longQuestion);
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("好")));

        collect(chatService.chat(USER_ID, new ChatRequest(null, SHOP_ID, longQuestion)));

        ArgumentCaptor<String> titleCaptor = ArgumentCaptor.forClass(String.class);
        verify(persistenceService).createConversation(eq(USER_ID), eq(SHOP_ID), titleCaptor.capture());
        assertThat(titleCaptor.getValue()).hasSize(30)
                .isEqualTo(longQuestion.substring(0, 30));
    }

    @Test
    void chatReusesExistingConversationWithoutCreatingOne() {
        when(persistenceService.requireOwnedConversation(CONVERSATION_ID, USER_ID))
                .thenReturn(conversation());
        when(retrieverService.retrieve(SHOP_ID, QUESTION)).thenReturn(answerableRetrieval());
        when(persistenceService.saveUserMessage(CONVERSATION_ID, QUESTION)).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID), eq("你好"), anyList(), anyInt()))
                .thenReturn(assistantMessage());
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("你"), ChatStreamChunk.text("好")));

        List<ChatEvent> events = collect(chatService.chat(USER_ID,
                new ChatRequest(CONVERSATION_ID, SHOP_ID, QUESTION)));

        assertThat(events).extracting(ChatEvent::type).last().isEqualTo(ChatEvent.TYPE_DONE);
        verify(persistenceService, never()).createConversation(anyLong(), anyLong(), anyString());
    }

    @Test
    void chatIncludesRecentHistoryInUserPrompt() {
        when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation());
        when(retrieverService.retrieve(SHOP_ID, QUESTION)).thenReturn(answerableRetrieval());
        when(persistenceService.saveUserMessage(CONVERSATION_ID, QUESTION)).thenReturn(userMessage());
        when(persistenceService.saveAssistantMessage(eq(CONVERSATION_ID), eq("你好"), anyList(), anyInt()))
                .thenReturn(assistantMessage());
        when(memory.recent(CONVERSATION_ID, ChatService.MEMORY_RECENT_LIMIT)).thenReturn(List.of(
                new ChatTurn(ChatTurn.ROLE_USER, "旧问题"),
                new ChatTurn(ChatTurn.ROLE_ASSISTANT, "旧回答")));
        ArgumentCaptor<String> userPromptCaptor = ArgumentCaptor.forClass(String.class);
        when(chatCompletionPort.streamChunks(anyString(), userPromptCaptor.capture(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("你"), ChatStreamChunk.text("好")));

        collect(chatService.chat(USER_ID, new ChatRequest(null, SHOP_ID, QUESTION)));

        assertThat(userPromptCaptor.getValue())
                .contains("历史对话")
                .contains("用户：旧问题")
                .contains("助手：旧回答")
                .contains("USER");
    }

    @Test
    void chatRejectsBlankQuestionBeforeRateLimit() {
        when(guardrail.validate(" ")).thenThrow(new BizException(ErrorCode.PARAM_INVALID, "问题不能为空"));

        Throwable error = catchThrowable(() -> chatService.chat(USER_ID,
                new ChatRequest(null, SHOP_ID, " ")).blockLast(Duration.ofSeconds(5)));

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        verify(valueOperations, never()).increment(anyString());
        verifyNoInteractions(retrieverService, persistenceService, chatCompletionPort);
    }

    @Test
    void chatPassesRegisteredToolsToCompletionPort() {
        stubAnswerableFlow(QUESTION);
        List<Object> tools = List.of("user-tools");
        when(toolRegistry.toolsFor(any(ToolContext.class))).thenReturn(tools);
        when(chatCompletionPort.streamChunks(anyString(), anyString(), anyList()))
                .thenReturn(Flux.just(ChatStreamChunk.text("好")));

        collect(chatService.chat(USER_ID, new ChatRequest(null, SHOP_ID, QUESTION)));

        verify(chatCompletionPort).streamChunks(anyString(), anyString(), eq(tools));
    }

    private void stubAnswerableFlow(String question) {
        // 三个用例共用本方法，其中两个在模型报错后不会走到落库，故统一放宽为 lenient。
        lenient().when(persistenceService.createConversation(eq(USER_ID), eq(SHOP_ID), anyString()))
                .thenReturn(conversation());
        lenient().when(retrieverService.retrieve(SHOP_ID, question)).thenReturn(answerableRetrieval());
        lenient().when(persistenceService.saveUserMessage(eq(CONVERSATION_ID), anyString()))
                .thenReturn(userMessage());
        lenient().when(persistenceService.saveAssistantMessage(
                eq(CONVERSATION_ID), anyString(), anyList(), anyInt()))
                .thenReturn(assistantMessage());
    }

    private static List<ChatEvent> collect(Flux<ChatEvent> flux) {
        List<ChatEvent> events = flux.collectList().block(Duration.ofSeconds(5));
        assertThat(events).isNotNull();
        return events;
    }

    private static AiConversation conversation() {
        AiConversation conversation = new AiConversation();
        conversation.setId(CONVERSATION_ID);
        conversation.setUserId(USER_ID);
        conversation.setShopId(SHOP_ID);
        conversation.setTitle(QUESTION);
        return conversation;
    }

    private static AiMessage userMessage() {
        AiMessage message = new AiMessage();
        message.setId(USER_MESSAGE_ID);
        message.setConversationId(CONVERSATION_ID);
        message.setRole(ChatTurn.ROLE_USER);
        message.setContent(QUESTION);
        return message;
    }

    private static AiMessage assistantMessage() {
        AiMessage message = new AiMessage();
        message.setId(ASSISTANT_MESSAGE_ID);
        message.setConversationId(CONVERSATION_ID);
        message.setRole(ChatTurn.ROLE_ASSISTANT);
        message.setContent("你好");
        return message;
    }

    private static RetrievalResult answerableRetrieval() {
        ScoredChunk chunk = new ScoredChunk(1L, 10L, SHOP_ID, "退款政策", "支持七天无理由退款", 0, 0.9,
                ScoredChunk.SOURCE_RRF);
        Citation citation = new Citation(1L, 10L, "退款政策", "支持七天无理由退款", ScoredChunk.SOURCE_RRF);
        return new RetrievalResult(List.of(chunk), List.of(citation), false, null);
    }
}
