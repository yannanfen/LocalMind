package com.localmind.trade.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.payment.dto.MockPayCallbackRequest;
import com.localmind.trade.payment.dto.PaymentResult;
import com.localmind.trade.payment.entity.Payment;
import com.localmind.trade.payment.mapper.PaymentMapper;
import com.localmind.trade.payment.support.PayStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Mock 支付回调（TR-29 / TR-30）。
 *
 * <p><b>处理顺序</b>（与《详细设计》§3.5 一致）：验签 → 插入支付流水 → 校验订单与金额 →
 * 订单置 {@code PAID} → 移除超时 ZSet → 返回成功。
 *
 * <p><b>幂等</b>：以 {@code uk_pay_no} / {@code uk_order_no} 为唯一裁决点。重复回调在
 * INSERT 阶段抛出 {@link DuplicateKeyException}，直接返回成功且<b>不</b>再次调用
 * {@code markPaid}、不重复写 Outbox；这与 {@code OrderService#markPaid} 自身对
 * {@code PAID} 的幂等互为兜底。
 *
 * <p><b>失败语义</b>：签名错误 {@code UNAUTHORIZED("签名错误")}；订单不存在
 * {@code NOT_FOUND("订单不存在")}；金额不一致 {@code CONFLICT("金额不一致")} 并告警；
 * 已取消/已完成等状态由 {@code markPaid} 抛 {@code CONFLICT("订单状态已变更")}，本层原样上抛，
 * 由全局异常处理映射为 409。
 *
 * <p><b>事务边界</b>：支付流水、订单状态与 Outbox 在同一事务内；金额不一致或状态冲突时
 * 流水插入随事务回滚，不会留下“有流水、无支付”的脏数据。
 */
@Service
public class PaymentService {

    /** Mock 渠道标识，写入 {@code payment.channel}。 */
    public static final String CHANNEL_MOCK = "MOCK";

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaySigner paySigner;
    private final PaymentMapper paymentMapper;
    private final OrderMapper orderMapper;
    private final OrderService orderService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;

    public PaymentService(PaySigner paySigner,
                          PaymentMapper paymentMapper,
                          OrderMapper orderMapper,
                          OrderService orderService,
                          StringRedisTemplate stringRedisTemplate,
                          ObjectMapper objectMapper) {
        this.paySigner = paySigner;
        this.paymentMapper = paymentMapper;
        this.orderMapper = orderMapper;
        this.orderService = orderService;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 处理 Mock 支付回调。
     *
     * @param req 回调请求（字段已由 Web 层做过基础校验）
     * @return 成功结果；重复回调同样返回 {@code SUCCESS}
     * @throws BizException {@code UNAUTHORIZED} 签名错误；{@code PARAM_INVALID} 请求或状态非法；
     *                      {@code NOT_FOUND} 订单不存在；{@code CONFLICT} 金额不一致或订单状态已变更
     */
    @Transactional
    public PaymentResult mockCallback(MockPayCallbackRequest req) {
        if (req == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "支付回调请求不能为空");
        }
        if (!paySigner.verify(req.orderNo(), req.amount(), req.payNo(), req.status(), req.sign())) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "签名错误");
        }
        // 本接口只受理成功回调；失败/未知状态若放行会把订单错置为 PAID
        if (!PayStatus.SUCCESS.equals(req.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "仅支持支付成功的回调");
        }

        Payment payment = buildPayment(req);
        try {
            paymentMapper.insert(payment);
        } catch (DuplicateKeyException exception) {
            // uk_pay_no / uk_order_no 命中：该笔支付已处理，直接成功且不重复产生副作用
            log.info("重复支付回调，幂等返回 orderNo={}, payNo={}", req.orderNo(), req.payNo());
            return PaymentResult.success(req.payNo(), req.orderNo());
        }

        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, req.orderNo()));
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (req.amount().compareTo(order.getPayAmount()) != 0) {
            log.warn("支付金额不一致 orderNo={} callbackAmount={} orderPayAmount={}",
                    req.orderNo(), req.amount(), order.getPayAmount());
            throw new BizException(ErrorCode.CONFLICT, "金额不一致");
        }

        // 状态 CAS、ORDER_PAID Outbox 与幂等语义都在 OrderService 内完成，这里不重复实现
        orderService.markPaid(req.orderNo(), req.payNo());
        stringRedisTemplate.opsForZSet().remove(OrderService.ORDER_EXPIRE_KEY, req.orderNo());

        return PaymentResult.success(req.payNo(), req.orderNo());
    }

    /**
     * 构造待插入的支付流水。
     *
     * <p>能走到这里说明验签与状态校验均已通过，因此状态固定 {@code SUCCESS} 并记录支付时间；
     * {@code rawPayload} 保存回调 JSON 原文，便于对账与排查。回调只含基本类型，
     * 序列化失败属于不可恢复的编程错误。
     */
    private Payment buildPayment(MockPayCallbackRequest req) {
        Payment payment = new Payment();
        payment.setPayNo(req.payNo());
        payment.setOrderNo(req.orderNo());
        payment.setChannel(CHANNEL_MOCK);
        payment.setAmount(req.amount());
        payment.setStatus(PayStatus.SUCCESS);
        payment.setPaidAt(LocalDateTime.now(ZONE));
        payment.setRawPayload(toJson(req));
        return payment;
    }

    private String toJson(MockPayCallbackRequest req) {
        try {
            return objectMapper.writeValueAsString(req);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("支付回调序列化失败", exception);
        }
    }
}
