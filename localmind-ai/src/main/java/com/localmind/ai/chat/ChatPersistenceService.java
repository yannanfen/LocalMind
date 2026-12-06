package com.localmind.ai.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 对话持久化服务（AI-24）。
 *
 * <p>集中处理会话、消息、usage 的落库与归属校验，全部复用现有 MyBatis-Plus
 * Mapper，不新增 XML。归属校验统一抛出 {@code NOT_FOUND："会话不存在"}，
 * 避免通过错误码差异探测他人会话是否存在。
 */
@Service
public class ChatPersistenceService {

    /** 默认分页大小。 */
    static final int DEFAULT_PAGE_SIZE = 20;
    /** 单页上限，防止一次拉取过多会话。 */
    static final int MAX_PAGE_SIZE = 100;
    /** 标题最大长度，与表结构保持一致。 */
    static final int MAX_TITLE_LENGTH = 100;
    /** 估算 token 时每个 token 对应的字符数。 */
    static final int CHARS_PER_TOKEN = 4;

    private static final Logger log = LoggerFactory.getLogger(ChatPersistenceService.class);

    private final AiConversationMapper conversationMapper;
    private final AiMessageMapper messageMapper;
    private final AiUsageMapper usageMapper;
    private final ObjectMapper objectMapper;

    public ChatPersistenceService(AiConversationMapper conversationMapper,
                                  AiMessageMapper messageMapper,
                                  AiUsageMapper usageMapper,
                                  ObjectMapper objectMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.usageMapper = usageMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 新建会话并落库。
     *
     * @param userId 归属用户
     * @param shopId 店铺 ID，可为空
     * @param title  标题，超长截断到 100 字符
     * @return 已回填主键的会话实体
     */
    public AiConversation createConversation(Long userId, Long shopId, String title) {
        AiConversation conversation = new AiConversation();
        conversation.setUserId(userId);
        conversation.setShopId(shopId);
        conversation.setTitle(normalizeTitle(title));
        conversationMapper.insert(conversation);
        return conversation;
    }

    /**
     * 校验会话归属，非本人或不存在统一按“会话不存在”处理。
     *
     * @param conversationId 会话 ID
     * @param userId         当前用户
     * @return 会话实体
     */
    public AiConversation requireOwnedConversation(Long conversationId, Long userId) {
        if (conversationId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "会话标识不能为空");
        }
        AiConversation conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "会话不存在");
        }
        return conversation;
    }

    /**
     * 保存用户消息。
     *
     * @param conversationId 会话 ID
     * @param content        问题正文
     * @return 已回填主键的消息实体
     */
    public AiMessage saveUserMessage(Long conversationId, String content) {
        return saveMessage(conversationId, ChatTurn.ROLE_USER, content, List.of(), 0);
    }

    /**
     * 保存助手回答，引用以 JSON 字符串落库。
     *
     * @param conversationId 会话 ID
     * @param content        回答正文
     * @param citations      引用列表，可为空
     * @param latencyMs      生成耗时，毫秒
     * @return 已回填主键的消息实体
     */
    public AiMessage saveAssistantMessage(Long conversationId, String content,
                                          List<Citation> citations, int latencyMs) {
        return saveMessage(conversationId, ChatTurn.ROLE_ASSISTANT, content, citations, latencyMs);
    }

    /**
     * 记录一次调用的 token 与费用估算。
     *
     * <p>token 来自 DeepSeek 真实 usage，或流式响应缺失时的字符估算，
     * 两者通过 {@link TokenUsage#estimated()} 区分，落库字段口径一致。
     *
     * @param userId         归属用户
     * @param conversationId 会话 ID
     * @param model          模型名
     * @param tokenUsage     token 用量，为空按 0 处理
     * @param latencyMs      耗时，毫秒
     * @param cost           预估费用，为空按 0 处理
     * @return 已回填主键的 usage 实体
     */
    public AiUsage recordUsage(Long userId, Long conversationId, String model,
                               TokenUsage tokenUsage, int latencyMs, BigDecimal cost) {
        TokenUsage tokens = tokenUsage == null ? TokenUsage.empty() : tokenUsage;
        AiUsage usage = new AiUsage();
        usage.setUserId(userId);
        usage.setConversationId(conversationId);
        usage.setModel(model);
        usage.setPromptTokens(tokens.promptTokens());
        usage.setCompletionTokens(tokens.completionTokens());
        usage.setTotalTokens(tokens.totalTokens());
        usage.setEstimated(tokens.estimated());
        usage.setLatencyMs(Math.max(0, latencyMs));
        usage.setCost(cost == null ? BigDecimal.ZERO : cost);
        usageMapper.insert(usage);
        return usage;
    }

    /**
     * 刷新会话最近更新时间，让会话列表按活跃度排序。
     *
     * @param conversation 会话实体，空对象直接忽略
     */
    public void touchConversation(AiConversation conversation) {
        if (conversation == null || conversation.getId() == null) {
            return;
        }
        AiConversation update = new AiConversation();
        update.setId(conversation.getId());
        // 显式赋值，保证 updateById 生成的 SQL 一定有 SET 子句。
        update.setUpdatedAt(LocalDateTime.now());
        conversationMapper.updateById(update);
        conversation.setUpdatedAt(update.getUpdatedAt());
    }

    /**
     * 分页查询当前用户会话。
     *
     * @param userId 当前用户
     * @param page   页码，从 1 开始
     * @param size   每页条数，上限 {@value #MAX_PAGE_SIZE}
     * @return 会话分页结果
     */
    public PageResult<ChatConversationResponse> listConversations(Long userId, long page, long size) {
        long current = page < 1 ? 1 : page;
        long limit = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Page<AiConversation> query = new Page<>(current, limit);
        LambdaQueryWrapper<AiConversation> wrapper = new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId)
                .orderByDesc(AiConversation::getUpdatedAt)
                .orderByDesc(AiConversation::getId);
        Page<AiConversation> result = conversationMapper.selectPage(query, wrapper);
        return PageResult.of(result, ChatConversationResponse::from);
    }

    /**
     * 查询会话下的全部消息，按时间正序。
     *
     * @param conversationId 会话 ID
     * @param userId         当前用户，用于归属校验
     * @return 消息列表
     */
    public List<ChatMessageResponse> listMessages(Long conversationId, Long userId) {
        requireOwnedConversation(conversationId, userId);
        List<AiMessage> messages = messageMapper.selectList(new LambdaQueryWrapper<AiMessage>()
                .eq(AiMessage::getConversationId, conversationId)
                .orderByAsc(AiMessage::getId));
        return messages.stream().map(this::toMessageResponse).toList();
    }

    /**
     * 删除会话及其消息（物理删除，避免残留脏数据）。
     *
     * @param conversationId 会话 ID
     * @param userId         当前用户，用于归属校验
     */
    public void deleteConversation(Long conversationId, Long userId) {
        requireOwnedConversation(conversationId, userId);
        messageMapper.delete(new LambdaQueryWrapper<AiMessage>()
                .eq(AiMessage::getConversationId, conversationId));
        conversationMapper.deleteById(conversationId);
    }

    /**
     * 写入消息反馈。
     *
     * @param messageId 消息 ID
     * @param userId    当前用户，用于归属校验
     * @param rating    1 赞、-1 踩
     */
    public void feedback(Long messageId, Long userId, Integer rating) {
        if (rating == null || (rating != 1 && rating != -1)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "反馈只能是 1（赞）或 -1（踩）");
        }
        AiMessage message = messageId == null ? null : messageMapper.selectById(messageId);
        if (message == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "消息不存在");
        }
        requireOwnedConversation(message.getConversationId(), userId);
        AiMessage update = new AiMessage();
        update.setId(messageId);
        update.setFeedback(rating);
        messageMapper.updateById(update);
    }

    private AiMessage saveMessage(Long conversationId, String role, String content,
                                  List<Citation> citations, int latencyMs) {
        AiMessage message = new AiMessage();
        message.setConversationId(conversationId);
        message.setRole(role);
        message.setContent(content == null ? "" : content);
        message.setTokens(estimateTokens(message.getContent()));
        message.setLatencyMs(Math.max(0, latencyMs));
        message.setCitations(writeCitations(citations));
        messageMapper.insert(message);
        return message;
    }

    private ChatMessageResponse toMessageResponse(AiMessage message) {
        return new ChatMessageResponse(message.getId(), message.getConversationId(),
                message.getRole(), message.getContent(), message.getTokens(),
                message.getLatencyMs(), readCitations(message.getCitations()),
                message.getFeedback(), message.getCreatedAt());
    }

    /**
     * 引用序列化为 JSON；无引用存 null，便于前端区分“无引用”与“空数组”。
     *
     * @param citations 引用列表
     * @return JSON 字符串或 null
     */
    String writeCitations(List<Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(citations);
        } catch (JsonProcessingException e) {
            log.warn("引用序列化失败，按无引用处理: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 反序列化引用 JSON，脏数据按空列表处理，不影响会话读取。
     *
     * @param json JSON 字符串
     * @return 引用列表
     */
    List<Citation> readCitations(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Citation>>() {
            });
        } catch (JsonProcessingException e) {
            log.warn("引用 JSON 解析失败，按无引用处理: {}", e.getMessage());
            return List.of();
        }
    }

    private static String normalizeTitle(String title) {
        String value = title == null ? "" : title.strip();
        return value.length() <= MAX_TITLE_LENGTH ? value : value.substring(0, MAX_TITLE_LENGTH);
    }

    /**
     * 按字符数粗略估算 token，至少为 1（非空文本）。
     *
     * @param text 文本
     * @return token 估算值
     */
    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, text.length() / CHARS_PER_TOKEN);
    }
}
