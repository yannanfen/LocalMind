package com.localmind.ai.facade;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.entity.AiUsage;
import com.localmind.ai.chat.mapper.AiConversationMapper;
import com.localmind.ai.chat.mapper.AiMessageMapper;
import com.localmind.ai.chat.mapper.AiUsageMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiFacadeImplTest {

    private static final Long USER_ID = 7L;

    @Mock
    private AiConversationMapper conversationMapper;

    @Mock
    private AiMessageMapper messageMapper;

    @Mock
    private AiUsageMapper usageMapper;

    @InjectMocks
    private AiFacadeImpl aiFacade;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, AiConversation.class);
        TableInfoHelper.initTableInfo(assistant, AiMessage.class);
        TableInfoHelper.initTableInfo(assistant, AiUsage.class);
    }

    @Test
    void conversationCountShouldReturnMapperCount() {
        when(conversationMapper.selectCount(any())).thenReturn(3L);

        assertThat(aiFacade.conversationCount(USER_ID)).isEqualTo(3L);
        verify(conversationMapper).selectCount(any());
    }

    @Test
    void conversationCountShouldReturnZeroWhenMapperReturnsNull() {
        when(conversationMapper.selectCount(any())).thenReturn(null);

        assertThat(aiFacade.conversationCount(USER_ID)).isZero();
    }

    @Test
    void countMethodsShouldReturnZeroForNullUserWithoutQuerying() {
        assertThat(aiFacade.conversationCount(null)).isZero();
        assertThat(aiFacade.messageCount(null)).isZero();

        verifyNoInteractions(conversationMapper, messageMapper);
    }

    @Test
    void messageCountShouldReturnZeroAndSkipMessageQueryWhenUserHasNoConversation() {
        when(conversationMapper.selectList(any())).thenReturn(List.of());

        assertThat(aiFacade.messageCount(USER_ID)).isZero();
        verifyNoInteractions(messageMapper);
    }

    @Test
    void messageCountShouldCountMessagesOfAllUserConversations() {
        when(conversationMapper.selectList(any()))
                .thenReturn(List.of(conversation(11L), conversation(12L)));
        when(messageMapper.selectCount(any())).thenReturn(9L);

        assertThat(aiFacade.messageCount(USER_ID)).isEqualTo(9L);
        verify(messageMapper).selectCount(any());
    }

    @Test
    void messageCountShouldIgnoreConversationsWithNullId() {
        when(conversationMapper.selectList(any())).thenReturn(List.of(conversation(null)));

        assertThat(aiFacade.messageCount(USER_ID)).isZero();
        verifyNoInteractions(messageMapper);
    }

    @Test
    void usageShouldSumTokensAndCost() {
        when(usageMapper.selectList(any())).thenReturn(List.of(
                usage(100, 50, "0.0100"),
                usage(200, 80, "0.0200")));

        AiUsageSummary summary = aiFacade.usage(USER_ID,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 5));

        assertThat(summary.promptTokens()).isEqualTo(300L);
        assertThat(summary.completionTokens()).isEqualTo(130L);
        assertThat(summary.cost()).isEqualByComparingTo("0.0300");
    }

    @Test
    void usageShouldReturnZeroSummaryWhenNoRows() {
        when(usageMapper.selectList(any())).thenReturn(List.of());

        AiUsageSummary summary = aiFacade.usage(USER_ID, null, null);

        assertThat(summary.promptTokens()).isZero();
        assertThat(summary.completionTokens()).isZero();
        assertThat(summary.cost()).isEqualByComparingTo("0");
    }

    @Test
    void usageShouldTolerateNullFields() {
        AiUsage row = new AiUsage();
        when(usageMapper.selectList(any())).thenReturn(List.of(row));

        AiUsageSummary summary = aiFacade.usage(USER_ID,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2));

        assertThat(summary.promptTokens()).isZero();
        assertThat(summary.completionTokens()).isZero();
        assertThat(summary.cost()).isEqualByComparingTo("0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void usageShouldApplyInclusiveDateRange() {
        LocalDate from = LocalDate.of(2026, 12, 1);
        LocalDate to = LocalDate.of(2026, 12, 5);
        when(usageMapper.selectList(any())).thenReturn(List.of());
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);

        aiFacade.usage(USER_ID, from, to);

        verify(usageMapper).selectList(captor.capture());
        AbstractWrapper<?, ?, ?> wrapper = (AbstractWrapper<?, ?, ?>) captor.getValue();
        wrapper.getSqlSegment();
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(from.atStartOfDay(), to.plusDays(1).atStartOfDay());
    }

    private AiConversation conversation(Long id) {
        AiConversation conversation = new AiConversation();
        conversation.setId(id);
        return conversation;
    }

    private AiUsage usage(int promptTokens, int completionTokens, String cost) {
        AiUsage usage = new AiUsage();
        usage.setPromptTokens(promptTokens);
        usage.setCompletionTokens(completionTokens);
        usage.setCost(new BigDecimal(cost));
        return usage;
    }
}
