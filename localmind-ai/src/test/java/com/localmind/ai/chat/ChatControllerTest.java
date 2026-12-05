package com.localmind.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.localmind.ai.rag.AnswerGuard;
import com.localmind.ai.rag.Citation;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.SecurityUtils;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

/**
 * {@link ChatController} 单元测试（AI-26）。
 *
 * <p>不启动 Spring MVC：直接调用控制器方法，验证 SSE 事件名映射、心跳不会
 * 让流无法结束，以及 feedback 的参数校验。登录态通过 mock 静态
 * {@link SecurityUtils#currentUserId()} 提供。
 */
@ExtendWith(MockitoExtension.class)
class ChatControllerTest {

    private static final Long USER_ID = 7L;
    private static final Long SHOP_ID = 9L;
    private static final Long CONVERSATION_ID = 100L;
    private static final Long MESSAGE_ID = 202L;

    @Mock
    private ChatService chatService;
    @Mock
    private ChatPersistenceService persistenceService;

    private ChatController controller;

    @BeforeEach
    void setUp() {
        controller = new ChatController(chatService, persistenceService);
    }

    @Test
    void chatShouldWrapEventsAsNamedSseAndCompleteAfterDone() {
        when(chatService.chat(eq(USER_ID), any(ChatRequest.class))).thenReturn(Flux.just(
                ChatEvent.delta("你", CONVERSATION_ID),
                ChatEvent.done(CONVERSATION_ID, MESSAGE_ID, List.of(citation()))));

        List<ServerSentEvent<ChatEvent>> events = subscribeChat();

        assertThat(events).hasSize(2);
        assertThat(events).extracting(event -> event.event())
                .containsExactly(ChatEvent.TYPE_DELTA, ChatEvent.TYPE_DONE);
        assertThat(events.get(0).data()).isNotNull();
        assertThat(events.get(0).data().content()).isEqualTo("你");
        assertThat(events.get(1).data()).isNotNull();
        assertThat(events.get(1).data().messageId()).isEqualTo(MESSAGE_ID);
        assertThat(events.get(1).data().citations()).hasSize(1);
    }

    @Test
    void chatShouldExposeRefusalReason() {
        when(chatService.chat(eq(USER_ID), any(ChatRequest.class))).thenReturn(Flux.just(
                ChatEvent.refusal("没有依据", CONVERSATION_ID, MESSAGE_ID, List.of(),
                        AnswerGuard.REASON_NO_EVIDENCE),
                ChatEvent.done(CONVERSATION_ID, MESSAGE_ID, List.of())));

        List<ServerSentEvent<ChatEvent>> events = subscribeChat();

        assertThat(events).extracting(event -> event.event())
                .containsExactly(ChatEvent.TYPE_REFUSAL, ChatEvent.TYPE_DONE);
        assertThat(events.get(0).data()).isNotNull();
        assertThat(events.get(0).data().reason()).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);
        assertThat(events.get(0).data().content()).isEqualTo("没有依据");
    }

    @Test
    void feedbackShouldDelegateValidRating() {
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<Void> response =
                    controller.feedback(MESSAGE_ID, new ChatController.FeedbackRequest(1));

            assertThat(response.getCode()).isZero();
        }
        verify(persistenceService).feedback(MESSAGE_ID, USER_ID, 1);
    }

    @Test
    void feedbackShouldRejectInvalidRatingBeforeReachingDatabase() {
        Throwable zero = catchThrowable(() ->
                controller.feedback(MESSAGE_ID, new ChatController.FeedbackRequest(0)));
        Throwable nullBody = catchThrowable(() ->
                controller.feedback(MESSAGE_ID, null));

        assertThat(zero).isInstanceOf(BizException.class);
        assertThat(((BizException) zero).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        assertThat(nullBody).isInstanceOf(BizException.class);
        assertThat(((BizException) nullBody).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        verifyNoInteractions(persistenceService);
    }

    @Test
    void conversationsShouldPassUserAndPagingToService() {
        ChatConversationResponse item = new ChatConversationResponse(CONVERSATION_ID, "标题",
                SHOP_ID, LocalDateTime.now(), LocalDateTime.now());
        when(persistenceService.listConversations(USER_ID, 2, 50))
                .thenReturn(new PageResult<>(List.of(item), 1L, 2L, 50L));

        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<PageResult<ChatConversationResponse>> response = controller.conversations(2, 50);

            assertThat(response.getData()).isNotNull();
            assertThat(response.getData().records()).hasSize(1);
            assertThat(response.getData().page()).isEqualTo(2);
        }
        verify(persistenceService).listConversations(USER_ID, 2, 50);
    }

    private List<ServerSentEvent<ChatEvent>> subscribeChat() {
        List<ServerSentEvent<ChatEvent>> events;
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);
            events = controller.chat(new ChatRequest(null, SHOP_ID, "如何退款"))
                    .collectList()
                    .block(Duration.ofSeconds(5));
        }
        assertThat(events).isNotNull();
        return events;
    }

    private static Citation citation() {
        return new Citation(1L, 10L, "退款政策", "支持七天无理由退款", "RRF");
    }
}
