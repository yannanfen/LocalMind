package com.localmind.ai.chat.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * 工具调用审计：记录参数与结果摘要，便于排障与风控回溯。
 */
@Getter
@Setter
@TableName("ai_tool_audit")
public class AiToolAudit extends BaseEntity {

    private Long userId;

    private Long conversationId;

    private String toolName;

    /** 调用参数 JSON。 */
    private String arguments;

    /** 结果摘要，不存全量敏感数据。 */
    private String resultSummary;

    /** 0 失败，1 成功。 */
    private Integer success;

    /** 工具执行耗时（毫秒）。 */
    private Integer costMs;
}
