package com.localmind.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.entity.AiUsage;
import com.localmind.ai.chat.mapper.AiConversationMapper;
import com.localmind.ai.chat.mapper.AiMessageMapper;
import com.localmind.ai.chat.mapper.AiUsageMapper;
import com.localmind.ai.chat.usage.TokenUsage;
import com.localmind.ai.rag.Citation;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link ChatPersistenceService} 单元测试（AI-26）。
 *
 * <p>纯 Mockito：Mapper 全部 mock，只有 {@link LambdaQueryWrapper} 的列缓存需要
 * 预热，做法与 {@code KbDocumentManageServiceTest} 一致。
 */
@ExtendWith(MockitoExtension.class)
class ChatPersistenceServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long OTHER_USER_ID = 8L;
    private static final Long CONVERSATION_ID = 100L;
    private static final Long MESSAGE_ID = 202L;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper 渲染 SQL 段依赖 MyBatis-Plus 列缓存，纯 Mockito 单测手动初始化
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AiConversation.class);
        TableInfoHelper.initTableInfo(assistant, AiMessage.class);
        TableInfoHelper.initTableInfo(assistant, AiUsage.class);
    }

    @Mock
    private AiConversationMapper conversationMapper;
    @Mock
    private AiMessageMapper messageMapper;
    @Mock
    private AiUsageMapper usageMapper;

    private ChatPersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        persistenceService = new ChatPersistenceService(conversationMapper, messageMapper,
                usageMapper, new ObjectMapper());
    }

    @Test
    void createConversationShouldFillOwnerAndInsert() {
        AiConversation conversation = persistenceService.createConversation(USER_ID, 9L, "如何退款");

        assertThat(conversation.getUserId()).isEqualTo(USER_ID);
        assertThat(conversation.getShopId()).isEqualTo(9L);
        assertThat(conversation.getTitle()).isEqualTo("如何退款");
        verify(conversationMapper).insert(conversation);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listConversationsShouldFilterByOwnerAndClampPageSize() {
        Page<AiConversation> page = new Page<>(1, 100);
        AiConversation conversation = conversation(CONVERSATION_ID, USER_ID);
        page.setRecords(List.of(conversation));
        page.setTotal(1L);
        when(conversationMapper.selectPage(any(Page.class), any())).thenReturn(page);

        PageResult<ChatConversationResponse> result =
                persistenceService.listConversations(USER_ID, 0, 1000);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(ChatPersistenceService.MAX_PAGE_SIZE);
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.records()).extracting(ChatConversationResponse::id)
                .containsExactly(CONVERSATION_ID);

        ArgumentCaptor<LambdaQueryWrapper<AiConversation>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(conversationMapper).selectPage(any(Page.class), queryCaptor.capture());
        String sql = queryCaptor.getValue().getSqlSegment().toLowerCase();
        assertThat(sql).contains("user_id").contains("order by updated_at desc");
    }

    @Test
    void requireOwnedConversationShouldRejectAnotherOwner() {
        when(conversationMapper.selectById(CONVERSATION_ID))
                .thenReturn(conversation(CONVERSATION_ID, OTHER_USER_ID));

        Throwable error = catchThrowable(() ->
                persistenceService.requireOwnedConversation(CONVERSATION_ID, USER_ID));

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(error).hasMessage("会话不存在");
    }

    @Test
    void saveAssistantMessageShouldSerializeCitationsAndEstimateTokens() {
        persistenceService.saveAssistantMessage(CONVERSATION_ID, "好的",
                List.of(citation()), 123);

        ArgumentCaptor<AiMessage> messageCaptor = ArgumentCaptor.forClass(AiMessage.class);
        verify(messageMapper).insert(messageCaptor.capture());
        AiMessage saved = messageCaptor.getValue();
        assertThat(saved.getConversationId()).isEqualTo(CONVERSATION_ID);
        assertThat(saved.getRole()).isEqualTo(ChatTurn.ROLE_ASSISTANT);
        assertThat(saved.getLatencyMs()).isEqualTo(123);
        assertThat(saved.getTokens()).isEqualTo(1);
        assertThat(saved.getCitations()).contains("\"chunkId\":1").contains("\"docId\":10");
    }

    @Test
    void recordUsageShouldPersistRealTokenValues() {
        persistenceService.recordUsage(USER_ID, CONVERSATION_ID, "deepseek-chat",
                TokenUsage.of(12, 8), 150, new BigDecimal("0.0012"));

        ArgumentCaptor<AiUsage> usageCaptor = ArgumentCaptor.forClass(AiUsage.class);
        verify(usageMapper).insert(usageCaptor.capture());
        AiUsage saved = usageCaptor.getValue();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getConversationId()).isEqualTo(CONVERSATION_ID);
        assertThat(saved.getModel()).isEqualTo("deepseek-chat");
        assertThat(saved.getPromptTokens()).isEqualTo(12);
        assertThat(saved.getCompletionTokens()).isEqualTo(8);
        assertThat(saved.getTotalTokens()).isEqualTo(20);
        assertThat(saved.getEstimated()).isFalse();
        assertThat(saved.getLatencyMs()).isEqualTo(150);
        assertThat(saved.getCost()).isEqualByComparingTo("0.0012");
    }

    @Test
    void recordUsageShouldPersistEstimatedFlagForFallbackValues() {
        persistenceService.recordUsage(USER_ID, CONVERSATION_ID, "deepseek-chat",
                TokenUsage.estimated(10, 5), 90, BigDecimal.ZERO);

        ArgumentCaptor<AiUsage> usageCaptor = ArgumentCaptor.forClass(AiUsage.class);
        verify(usageMapper).insert(usageCaptor.capture());
        assertThat(usageCaptor.getValue().getEstimated()).isTrue();
        assertThat(usageCaptor.getValue().getTotalTokens()).isEqualTo(15);
    }

    @Test
    void feedbackShouldRejectInvalidRating() {
        Throwable zero = catchThrowable(() -> persistenceService.feedback(MESSAGE_ID, USER_ID, 0));
        Throwable nullRating = catchThrowable(() -> persistenceService.feedback(MESSAGE_ID, USER_ID, null));

        assertThat(zero).isInstanceOf(BizException.class);
        assertThat(((BizException) zero).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        assertThat(nullRating).isInstanceOf(BizException.class);
        assertThat(((BizException) nullRating).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        verifyNoInteractions(messageMapper);
    }

    @Test
    void feedbackShouldVerifyOwnershipAndUpdateRating() {
        AiMessage message = new AiMessage();
        message.setId(MESSAGE_ID);
        message.setConversationId(CONVERSATION_ID);
        when(messageMapper.selectById(MESSAGE_ID)).thenReturn(message);
        when(conversationMapper.selectById(CONVERSATION_ID))
                .thenReturn(conversation(CONVERSATION_ID, USER_ID));

        persistenceService.feedback(MESSAGE_ID, USER_ID, -1);

        ArgumentCaptor<AiMessage> updateCaptor = ArgumentCaptor.forClass(AiMessage.class);
        verify(messageMapper).updateById(updateCaptor.capture());
        assertThat(updateCaptor.getValue().getId()).isEqualTo(MESSAGE_ID);
        assertThat(updateCaptor.getValue().getFeedback()).isEqualTo(-1);
    }

    @Test
    void deleteConversationShouldDeleteMessagesThenConversation() {
        when(conversationMapper.selectById(CONVERSATION_ID))
                .thenReturn(conversation(CONVERSATION_ID, USER_ID));

        persistenceService.deleteConversation(CONVERSATION_ID, USER_ID);

        InOrder order = inOrder(messageMapper, conversationMapper);
        order.verify(messageMapper).delete(any());
        order.verify(conversationMapper).deleteById(CONVERSATION_ID);
    }

    @Test
    void listMessagesShouldParseCitationsAndVerifyOwnership() {
        AiMessage withCitations = new AiMessage();
        withCitations.setId(MESSAGE_ID);
        withCitations.setConversationId(CONVERSATION_ID);
        withCitations.setRole(ChatTurn.ROLE_ASSISTANT);
        withCitations.setContent("回答");
        withCitations.setCitations("[{\"chunkId\":1,\"docId\":10,\"title\":\"退款政策\","
                + "\"snippet\":\"支持七天无理由退款\",\"source\":\"RRF\"}]");
        withCitations.setFeedback(1);
        AiMessage plain = new AiMessage();
        plain.setId(MESSAGE_ID + 1);
        plain.setConversationId(CONVERSATION_ID);
        plain.setRole(ChatTurn.ROLE_USER);
        plain.setContent("问题");
        when(conversationMapper.selectById(CONVERSATION_ID))
                .thenReturn(conversation(CONVERSATION_ID, USER_ID));
        when(messageMapper.selectList(any())).thenReturn(List.of(plain, withCitations));

        List<ChatMessageResponse> messages =
                persistenceService.listMessages(CONVERSATION_ID, USER_ID);

        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).citations()).isEmpty();
        assertThat(messages.get(1).citations()).hasSize(1);
        assertThat(messages.get(1).citations().get(0).docId()).isEqualTo(10L);
        assertThat(messages.get(1).feedback()).isEqualTo(1);
        verify(messageMapper, never()).insert(any(AiMessage.class));
    }

    private static AiConversation conversation(Long id, Long userId) {
        AiConversation conversation = new AiConversation();
        conversation.setId(id);
        conversation.setUserId(userId);
        conversation.setShopId(9L);
        conversation.setTitle("如何退款");
        return conversation;
    }

    private static Citation citation() {
        return new Citation(1L, 10L, "退款政策", "支持七天无理由退款", "RRF");
    }
}
