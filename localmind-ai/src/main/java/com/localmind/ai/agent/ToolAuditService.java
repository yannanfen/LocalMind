package com.localmind.ai.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.chat.entity.AiToolAudit;
import com.localmind.ai.chat.mapper.AiToolAuditMapper;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 工具调用审计（AI-27）。
 *
 * <p>每次工具调用写一条 {@code ai_tool_audit}：工具名、参数 JSON、结果摘要
 * （最长 {@value #MAX_SUMMARY_LENGTH} 字符）、成功标记与耗时。审计属于旁路能力，
 * 写库失败只记录告警，绝不影响工具本身的返回。
 */
@Service
public class ToolAuditService {

    /** 结果摘要上限，与 {@code ai_tool_audit.result_summary VARCHAR(500)} 对齐。 */
    static final int MAX_SUMMARY_LENGTH = 500;

    private static final Logger log = LoggerFactory.getLogger(ToolAuditService.class);

    /** 参数序列化只用于写审计，不需要容器级 ObjectMapper 配置。 */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final AiToolAuditMapper auditMapper;

    public ToolAuditService(AiToolAuditMapper auditMapper) {
        this.auditMapper = auditMapper;
    }

    /**
     * 记录一次工具调用。
     *
     * @param context   调用上下文，可为 {@code null}（仅测试/降级场景）
     * @param toolName  工具名
     * @param arguments 入参，序列化为 JSON；可为 {@code null}
     * @param result    返回给模型的文本，落库前截断
     * @param success   是否成功
     * @param costMs    耗时毫秒
     */
    public void record(ToolContext context, String toolName, Map<String, Object> arguments,
                       String result, boolean success, long costMs) {
        try {
            AiToolAudit audit = new AiToolAudit();
            if (context != null) {
                audit.setUserId(context.userId());
            }
            audit.setToolName(toolName);
            audit.setArguments(toJson(arguments));
            audit.setResultSummary(truncate(result));
            audit.setSuccess(success ? 1 : 0);
            audit.setCostMs(toCostMs(costMs));
            auditMapper.insert(audit);
        } catch (RuntimeException exception) {
            log.warn("写入工具调用审计失败：tool={}, userId={}", toolName,
                    context == null ? null : context.userId(), exception);
        }
    }

    private static String toJson(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return "{}";
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(arguments);
        } catch (JsonProcessingException exception) {
            log.warn("工具参数序列化失败: {}", exception.getMessage());
            return "{}";
        }
    }

    private static String truncate(String result) {
        if (result == null || result.length() <= MAX_SUMMARY_LENGTH) {
            return result;
        }
        return result.substring(0, MAX_SUMMARY_LENGTH);
    }

    private static int toCostMs(long costMs) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, costMs));
    }
}
