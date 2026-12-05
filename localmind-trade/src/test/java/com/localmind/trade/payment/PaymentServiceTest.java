package com.localmind.trade.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.payment.dto.MockPayCallbackRequest;
import com.localmind.trade.payment.dto.PaymentResult;
import com.localmind.trade.payment.entity.Payment;
import com.localmind.trade.payment.mapper.PaymentMapper;
import com.localmind.trade.payment.service.PaymentService;
import com.localmind.trade.payment.service.PaySigner;
import com.localmind.trade.payment.support.PayStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-29 / TR-30 / TR-31：Mock 支付回调链路（TC-PAY-01~05）。
 *
 * <p>本测试只验证 {@code PaymentService} 的编排：验签 → 插流水 → 查单/金额 → markPaid → 移 ZSet；
 * 签名算法本身由 {@link PaySignerTest} 覆盖，{@code markPaid} 的 CAS 语义由订单测试覆盖。
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final String ORDER_NO = "LM20261205203000123456";
    private static final String PAY_NO = "PAY20261205203000001";
    private static final String SIGN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final BigDecimal AMOUNT = new BigDecimal("59.90");

    @Mock
    private PaySigner paySigner;

    @Mock
    private PaymentMapper paymentMapper;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderService orderService;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private PaymentService paymentService;

    @BeforeEach
    void setUpRedis() {
        // 失败用例不会走到 Redis，用 lenient 避免 strict stubbing 误报
        lenient().when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    /** TC-PAY-01：正常回调 → 流水落库、订单置 PAID、移除 ZSet，返回 SUCCESS。 */
    @Test
    void normalCallbackShouldPersistPaymentMarkPaidAndRemoveExpireMember() throws Exception {
        when(paySigner.verify(eq(ORDER_NO), eq(AMOUNT), eq(PAY_NO), eq(PayStatus.SUCCESS), eq(SIGN)))
                .thenReturn(true);
        when(paymentMapper.insert(any(Payment.class))).thenReturn(1);
        when(orderMapper.selectOne(any())).thenReturn(createdOrder());

        PaymentResult result = paymentService.mockCallback(request(PayStatus.SUCCESS, AMOUNT));

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment saved = captor.getValue();
        assertThat(saved.getPayNo()).isEqualTo(PAY_NO);
        assertThat(saved.getOrderNo()).isEqualTo(ORDER_NO);
        assertThat(saved.getChannel()).isEqualTo(PaymentService.CHANNEL_MOCK);
        assertThat(saved.getAmount()).isEqualByComparingTo(AMOUNT);
        assertThat(saved.getStatus()).isEqualTo(PayStatus.SUCCESS);
        assertThat(saved.getPaidAt()).isNotNull();

        JsonNode rawPayload = new ObjectMapper().readTree(saved.getRawPayload());
        assertThat(rawPayload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(rawPayload.get("payNo").asText()).isEqualTo(PAY_NO);
        assertThat(rawPayload.get("amount").decimalValue()).isEqualByComparingTo(AMOUNT);
        assertThat(rawPayload.get("status").asText()).isEqualTo(PayStatus.SUCCESS);

        verify(orderService).markPaid(ORDER_NO, PAY_NO);
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO);

        assertThat(result.payNo()).isEqualTo(PAY_NO);
        assertThat(result.orderNo()).isEqualTo(ORDER_NO);
        assertThat(result.status()).isEqualTo(PayStatus.SUCCESS);
    }

    /** TC-PAY-02：重复回调 → 唯一索引冲突按已处理返回成功，不重复 markPaid、不发事件。 */
    @Test
    void duplicateCallbackShouldReturnSuccessWithoutSideEffects() {
        when(paySigner.verify(eq(ORDER_NO), eq(AMOUNT), eq(PAY_NO), eq(PayStatus.SUCCESS), eq(SIGN)))
                .thenReturn(true);
        when(paymentMapper.insert(any(Payment.class)))
                .thenThrow(new DuplicateKeyException("uk_pay_no"));

        PaymentResult result = paymentService.mockCallback(request(PayStatus.SUCCESS, AMOUNT));

        assertThat(result.payNo()).isEqualTo(PAY_NO);
        assertThat(result.orderNo()).isEqualTo(ORDER_NO);
        assertThat(result.status()).isEqualTo(PayStatus.SUCCESS);

        verify(orderService, never()).markPaid(any(), any());
        verify(zSetOperations, never()).remove(any(), any());
        verifyNoInteractions(orderMapper);
    }

    /** TC-PAY-03：金额不符 → 409「金额不一致」，不置 PAID、不移除 ZSet。 */
    @Test
    void amountMismatchShouldConflictWithoutMarkPaid() {
        when(paySigner.verify(eq(ORDER_NO), eq(AMOUNT), eq(PAY_NO), eq(PayStatus.SUCCESS), eq(SIGN)))
                .thenReturn(true);
        when(paymentMapper.insert(any(Payment.class))).thenReturn(1);
        Order order = createdOrder();
        order.setPayAmount(new BigDecimal("100.00"));
        when(orderMapper.selectOne(any())).thenReturn(order);

        assertThatThrownBy(() -> paymentService.mockCallback(request(PayStatus.SUCCESS, AMOUNT)))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("金额不一致");
                });

        verify(orderService, never()).markPaid(any(), any());
        verify(zSetOperations, never()).remove(any(), any());
    }

    /** TC-PAY-04：签名错误 → 401「签名错误」，不插流水、不查订单。 */
    @Test
    void invalidSignatureShouldBeUnauthorizedBeforePersisting() {
        when(paySigner.verify(eq(ORDER_NO), eq(AMOUNT), eq(PAY_NO), eq(PayStatus.SUCCESS), eq(SIGN)))
                .thenReturn(false);

        assertThatThrownBy(() -> paymentService.mockCallback(request(PayStatus.SUCCESS, AMOUNT)))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
                    assertThat(exception.getMessage()).isEqualTo("签名错误");
                });

        verifyNoInteractions(paymentMapper, orderMapper, orderService, stringRedisTemplate);
    }

    /** TC-PAY-05：已取消订单 → markPaid 的 409「订单状态已变更」原样上抛，不置 PAID。 */
    @Test
    void cancelledOrderShouldPropagateConflictAndKeepPaymentUnpaid() {
        when(paySigner.verify(eq(ORDER_NO), eq(AMOUNT), eq(PAY_NO), eq(PayStatus.SUCCESS), eq(SIGN)))
                .thenReturn(true);
        when(paymentMapper.insert(any(Payment.class))).thenReturn(1);
        Order cancelled = createdOrder();
        cancelled.setStatus(OrderStatus.CANCELLED);
        when(orderMapper.selectOne(any())).thenReturn(cancelled);
        doThrow(new BizException(ErrorCode.CONFLICT, "订单状态已变更"))
                .when(orderService).markPaid(ORDER_NO, PAY_NO);

        assertThatThrownBy(() -> paymentService.mockCallback(request(PayStatus.SUCCESS, AMOUNT)))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("订单状态已变更");
                });

        verify(zSetOperations, never()).remove(any(), any());
    }

    private static MockPayCallbackRequest request(String status, BigDecimal amount) {
        return new MockPayCallbackRequest(ORDER_NO, PAY_NO, amount, status, SIGN);
    }

    private static Order createdOrder() {
        Order order = new Order();
        order.setOrderNo(ORDER_NO);
        order.setPayAmount(AMOUNT);
        order.setStatus(OrderStatus.CREATED);
        return order;
    }
}
