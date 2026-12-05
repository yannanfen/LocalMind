package com.localmind.ai.chat.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 模型用量流水：一次模型调用一条，供额度控制与报表汇总。
 */
@Getter
@Setter
@TableName("ai_usage")
public class AiUsage extends BaseEntity {

    private Long userId;

    private Long conversationId;

    private String model;

    private Integer promptTokens;

    private Integer completionTokens;

    /** 端到端耗时，毫秒。 */
    private Integer latencyMs;

    /** 预估费用，单位元。 */
    private BigDecimal cost;
}
