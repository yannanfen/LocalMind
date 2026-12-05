package com.localmind.trade.outbox;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 事务性发件箱写入（TR-44）：业务事务内落一条 {@code NEW} 事件，由 {@link OutboxPublisher}
 * 异步投递到 Kafka。
 *
 * <p><b>状态取值</b>沿用既有 {@code outbox_event} 表与实体：{@code NEW} 表示待投递，
 * {@code SENT}/{@code FAILED} 为终态；不新增列，避免为发件箱单独改 schema。
 * {@code next_retry_at} 置为当前时间，使事件在提交后即可被下一轮扫描捞到。
 *
 * <p><b>为什么在业务事务内</b>：事件与订单/优惠券在同一个数据库事务里提交，避免“事件已发、
 * 业务回滚”或“业务成功、事件丢失”。本方法标注 {@link Transactional} 是为了单独调用时
 * 也能原子插入；被已有事务调用时加入外层事务（REQUIRED），不会提前提交。
 */
@Service
public class OutboxService {

    /** 待投递状态。 */
    public static final String STATUS_NEW = "NEW";

    /** 投递成功终态。 */
    public static final String STATUS_SENT = "SENT";

    /** 达到最大重试次数后的终态。 */
    public static final String STATUS_FAILED = "FAILED";

    /** 订单聚合类型。 */
    public static final String AGGREGATE_TYPE_ORDER = "ORDER";

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);

    private final OutboxEventMapper outboxEventMapper;

    public OutboxService(OutboxEventMapper outboxEventMapper) {
        this.outboxEventMapper = Objects.requireNonNull(outboxEventMapper, "outboxEventMapper 不能为空");
    }

    /**
     * 追加一条待投递事件。
     *
     * @param eventType 事件类型，如 {@code ORDER_CREATED}；不能为空
     * @param payload   事件负载 JSON；不能为空
     * @param bizKey    业务键，如订单号；写入 {@code aggregate_id}，同时作为 Kafka 消息 key
     * @throws BizException {@code PARAM_INVALID} 任一参数为空
     */
    @Transactional
    public void append(String eventType, String payload, String bizKey) {
        if (eventType == null || eventType.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "事件类型不能为空");
        }
        if (payload == null || payload.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "事件负载不能为空");
        }
        if (bizKey == null || bizKey.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "业务键不能为空");
        }

        OutboxEvent event = new OutboxEvent();
        event.setAggregateType(resolveAggregateType(eventType));
        event.setAggregateId(bizKey);
        event.setEventType(eventType);
        event.setPayload(payload);
        event.setStatus(STATUS_NEW);
        event.setRetryCount(0);
        event.setNextRetryAt(LocalDateTime.now());
        outboxEventMapper.insert(event);
        log.debug("Outbox 事件已写入：eventType={}, bizKey={}, id={}", eventType, bizKey, event.getId());
    }

    /**
     * 从事件类型推断聚合类型：{@code ORDER_CREATED} → {@code ORDER}，{@code COUPON_*} → {@code COUPON}。
     * 只有一段时退回默认的 {@link #AGGREGATE_TYPE_ORDER}。
     */
    static String resolveAggregateType(String eventType) {
        int separator = eventType.indexOf('_');
        return separator > 0 ? eventType.substring(0, separator) : AGGREGATE_TYPE_ORDER;
    }
}
