package com.localmind.trade.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 事务性发件箱事件：与业务写库在同一事务内落库，由后续的 OutboxPublisher 异步投递。
 *
 * <p>状态取值 {@code NEW} / {@code SENT} / {@code FAILED}；{@code nextRetryAt} 为下次可投递时间，
 * 为 {@code null} 表示立即可投递。
 */
@Getter
@Setter
@TableName("outbox_event")
public class OutboxEvent extends BaseEntity {

    /** 聚合类型，如 {@code ORDER}。 */
    private String aggregateType;

    /** 聚合 ID，如订单号。 */
    private String aggregateId;

    /** 事件类型，如 {@code ORDER_CREATED}。 */
    private String eventType;

    /** 事件负载 JSON。 */
    private String payload;

    /** NEW / SENT / FAILED */
    private String status;

    /** 已重试次数。 */
    private Integer retryCount;

    /** 下次可投递时间，null 表示立即可投递。 */
    private LocalDateTime nextRetryAt;
}
