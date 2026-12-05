package com.localmind.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.localmind.ai.metrics.AiMetrics;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.facade.OrderBrief;
import com.localmind.trade.facade.TradeFacade;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.support.CouponStatus;
import com.localmind.trade.support.CouponType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link UserTools} 单元测试（AI-31）。
 *
 * <p>不启动 Spring、不联网：只验证工具自身对用户边界、格式化与审计调用。
 */
@ExtendWith(MockitoExtension.class)
class UserToolsTest {

    private static final Long USER_ID = 7L;
    private static final Long SHOP_ID = 9L;
    private static final String ORDER_NO = "LM20261206001";

    @Mock
    private TradeFacade tradeFacade;
    @Mock
    private ToolAuditService auditService;
    @Mock
    private PendingActionService pendingActionService;
    @Mock
    private ProductMapper productMapper;

    private UserTools tools;

    @BeforeEach
    void setUp() {
        tools = new UserTools(USER_ID, SHOP_ID, tradeFacade, auditService, pendingActionService,
                productMapper, new AiMetrics(null));
    }

    @Test
    void queryOrderReturnsOwnOrderSummary() {
        when(tradeFacade.queryOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatus.CREATED));

        String text = tools.queryOrder(ORDER_NO);

        assertThat(text).contains(ORDER_NO).contains("待支付").contains("90.00");
        verify(auditService).record(any(ToolContext.class), eq("queryOrder"), anyMap(),
                anyString(), eq(true), anyLong());
    }

    @Test
    void queryOrderOfAnotherUserLooksLikeNotFound() {
        when(tradeFacade.queryOrder(USER_ID, ORDER_NO))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "订单不存在或不属于该用户"));

        String text = tools.queryOrder(ORDER_NO);

        assertThat(text).isEqualTo(UserTools.MESSAGE_ORDER_NOT_FOUND);
        verify(auditService).record(any(ToolContext.class), eq("queryOrder"), anyMap(),
                anyString(), eq(false), anyLong());
    }

    @Test
    void listUserCouponsLimitsToTwentyAndFormatsFields() {
        List<UserCouponResponse> coupons = IntStream.rangeClosed(1, 25)
                .mapToObj(UserToolsTest::coupon)
                .toList();
        when(tradeFacade.listCoupons(USER_ID, null)).thenReturn(coupons);

        String text = tools.listUserCoupons(null);

        assertThat(text).contains("共 25 张").contains("以下为前 20 张")
                .contains("券1").contains("立减 20.00 元").contains("门槛 100.00 元")
                .contains("有效期至 2027-01-01 00:00").doesNotContain("券25");
        assertThat(text.lines().count()).isEqualTo(21);
        verify(auditService).record(any(ToolContext.class), eq("listUserCoupons"), anyMap(),
                anyString(), eq(true), anyLong());
    }

    @Test
    void recommendProductsUsesSessionShopAndReturnsStock() {
        Product product = new Product();
        product.setId(1L);
        product.setName("招牌牛肉面");
        product.setPrice(new BigDecimal("28.00"));
        product.setStock(12);
        when(productMapper.selectList(any())).thenReturn(List.of(product));

        String text = tools.recommendProducts(null, "50", 3);

        assertThat(text).contains("招牌牛肉面").contains("28.00").contains("12 件");
        verify(auditService).record(any(ToolContext.class), eq("recommendProducts"), anyMap(),
                anyString(), eq(true), anyLong());
    }

    @Test
    void recommendProductsWithoutShopReturnsHint() {
        UserTools stateless = new UserTools(USER_ID, null, tradeFacade, auditService,
                pendingActionService, productMapper, new AiMetrics(null));

        String text = stateless.recommendProducts(null, null, null);

        assertThat(text).contains("未关联店铺");
        verify(productMapper, never()).selectList(any());
        verify(auditService).record(any(ToolContext.class), eq("recommendProducts"), anyMap(),
                anyString(), eq(false), anyLong());
    }

    @Test
    void createBookingOnlyCreatesPendingAction() {
        PendingAction action = new PendingAction("pa_abc", USER_ID, SHOP_ID, 2,
                "2026-12-06T18:00:00", "靠窗", "2026-12-06T12:00:00");
        when(pendingActionService.create(USER_ID, SHOP_ID, 2, "2026-12-06 18:00", "靠窗"))
                .thenReturn(action);

        String text = tools.createBooking(2, "2026-12-06 18:00", "靠窗");

        assertThat(text).contains("已生成预约确认请求").contains("ID=pa_abc").contains("请用户确认");
        verify(pendingActionService).create(USER_ID, SHOP_ID, 2, "2026-12-06 18:00", "靠窗");
        verify(auditService).record(any(ToolContext.class), eq("createBooking"), anyMap(),
                anyString(), eq(true), anyLong());
    }

    private static OrderBrief order(String status) {
        return new OrderBrief(ORDER_NO, SHOP_ID, status, new BigDecimal("100.00"),
                new BigDecimal("10.00"), new BigDecimal("90.00"),
                LocalDateTime.of(2026, 12, 6, 12, 0));
    }

    private static UserCouponResponse coupon(int index) {
        return new UserCouponResponse((long) index, 1L, "券" + index, CouponType.FULL_REDUCTION,
                new BigDecimal("100.00"), new BigDecimal("20.00"), null, CouponStatus.UNUSED,
                LocalDateTime.of(2027, 1, 1, 0, 0), LocalDateTime.of(2026, 12, 1, 0, 0), null, null);
    }
}
