package com.localmind.trade.facade;

import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TradeFacadeImpl} 单元测试：纯 Mockito，验证门面只做委托/转换/异常包装。
 */
@ExtendWith(MockitoExtension.class)
class TradeFacadeImplTest {

    private static final Long USER_ID = 1001L;

    private static final Long SHOP_ID = 2002L;

    private static final String ORDER_NO = "LM202612050001";

    private static final LocalDateTime EXPIRE_AT = LocalDateTime.of(2026, 12, 5, 22, 0);

    @Mock
    private OrderService orderService;

    @Mock
    private CouponService couponService;

    @Mock
    private ProductMapper productMapper;

    private TradeFacadeImpl facade;

    @BeforeEach
    void setUp() {
        facade = new TradeFacadeImpl(orderService, couponService, productMapper);
    }

    @Test
    @DisplayName("订单查询：透传 userId/orderNo，并转换详情为门面摘要")
    void queryOrderShouldMapDetail() {
        OrderResponse detail = new OrderResponse(
                ORDER_NO, SHOP_ID, "CREATED",
                new BigDecimal("100.00"), new BigDecimal("10.00"), new BigDecimal("90.00"),
                EXPIRE_AT, List.of());
        when(orderService.detail(USER_ID, ORDER_NO)).thenReturn(detail);

        OrderBrief brief = facade.queryOrder(USER_ID, ORDER_NO);

        assertThat(brief.orderNo()).isEqualTo(ORDER_NO);
        assertThat(brief.shopId()).isEqualTo(SHOP_ID);
        assertThat(brief.status()).isEqualTo("CREATED");
        assertThat(brief.totalAmount()).isEqualByComparingTo("100.00");
        assertThat(brief.discountAmount()).isEqualByComparingTo("10.00");
        assertThat(brief.payAmount()).isEqualByComparingTo("90.00");
        assertThat(brief.expireAt()).isEqualTo(EXPIRE_AT);
        verify(orderService).detail(USER_ID, ORDER_NO);
    }

    @Test
    @DisplayName("订单查询：订单不存在等业务异常原样透传")
    void queryOrderShouldPassThroughBizException() {
        BizException notFound = new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        when(orderService.detail(USER_ID, ORDER_NO)).thenThrow(notFound);

        BizException thrown = catchThrowableOfType(
                () -> facade.queryOrder(USER_ID, ORDER_NO), BizException.class);

        assertThat(thrown).isSameAs(notFound);
        assertThat(thrown.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("订单查询：未预期异常包装为 INTERNAL")
    void queryOrderShouldWrapUnexpectedException() {
        when(orderService.detail(USER_ID, ORDER_NO)).thenThrow(new IllegalStateException("db down"));

        BizException thrown = catchThrowableOfType(
                () -> facade.queryOrder(USER_ID, ORDER_NO), BizException.class);

        assertThat(thrown).isNotNull();
        assertThat(thrown.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(thrown.getMessage()).isEqualTo("查询订单失败");
    }

    @Test
    @DisplayName("券列表：按第 1 页、每页 100 条查询并返回记录")
    void listCouponsShouldDelegateAndReturnRecords() {
        UserCouponResponse coupon = new UserCouponResponse(
                1L, 2L, "满 100 减 10", "FULL_REDUCTION",
                new BigDecimal("100.00"), new BigDecimal("10.00"), null,
                "UNUSED", LocalDateTime.of(2026, 12, 31, 23, 59), LocalDateTime.now(), null, null);
        when(couponService.mine(USER_ID, "UNUSED", 1L, 100L))
                .thenReturn(new PageResult<>(List.of(coupon), 1L, 1L, 100L));

        List<UserCouponResponse> result = facade.listCoupons(USER_ID, "UNUSED");

        assertThat(result).containsExactly(coupon);
        verify(couponService).mine(USER_ID, "UNUSED", 1L, 100L);
    }

    @Test
    @DisplayName("券列表：没有券时返回空列表")
    void listCouponsShouldReturnEmptyList() {
        when(couponService.mine(USER_ID, null, 1L, 100L))
                .thenReturn(new PageResult<>(List.of(), 0L, 1L, 100L));

        assertThat(facade.listCoupons(USER_ID, null)).isEmpty();
    }

    @Test
    @DisplayName("券列表：未预期异常包装为 INTERNAL")
    void listCouponsShouldWrapUnexpectedException() {
        when(couponService.mine(USER_ID, null, 1L, 100L)).thenThrow(new IllegalStateException("db down"));

        BizException thrown = catchThrowableOfType(
                () -> facade.listCoupons(USER_ID, null), BizException.class);

        assertThat(thrown).isNotNull();
        assertThat(thrown.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(thrown.getMessage()).isEqualTo("查询优惠券失败");
    }

    @Test
    @DisplayName("推荐 limit：收敛到 1..20")
    void clampLimitShouldStayWithinRange() {
        assertThat(TradeFacadeImpl.clampLimit(-5)).isEqualTo(1);
        assertThat(TradeFacadeImpl.clampLimit(0)).isEqualTo(1);
        assertThat(TradeFacadeImpl.clampLimit(1)).isEqualTo(1);
        assertThat(TradeFacadeImpl.clampLimit(10)).isEqualTo(10);
        assertThat(TradeFacadeImpl.clampLimit(20)).isEqualTo(20);
        assertThat(TradeFacadeImpl.clampLimit(21)).isEqualTo(20);
        assertThat(TradeFacadeImpl.clampLimit(999)).isEqualTo(20);
    }

    @Test
    @DisplayName("推荐：在售商品转换为精简 DTO")
    void recommendShouldMapProducts() {
        Product first = product(11L, "拿铁", "18.00");
        Product second = product(10L, "美式", "15.00");
        when(productMapper.selectList(any())).thenReturn(List.of(first, second));

        List<ProductBrief> result = facade.recommend(SHOP_ID, 5);

        assertThat(result).containsExactly(
                new ProductBrief(11L, "拿铁", new BigDecimal("18.00")),
                new ProductBrief(10L, "美式", new BigDecimal("15.00")));
        verify(productMapper).selectList(any());
    }

    @Test
    @DisplayName("推荐：没有在售商品返回空列表")
    void recommendShouldReturnEmptyList() {
        when(productMapper.selectList(any())).thenReturn(List.of());

        assertThat(facade.recommend(SHOP_ID, 5)).isEmpty();
    }

    @Test
    @DisplayName("推荐：未预期异常包装为 INTERNAL")
    void recommendShouldWrapUnexpectedException() {
        when(productMapper.selectList(any())).thenThrow(new IllegalStateException("db down"));

        BizException thrown = catchThrowableOfType(
                () -> facade.recommend(SHOP_ID, 5), BizException.class);

        assertThat(thrown).isNotNull();
        assertThat(thrown.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        assertThat(thrown.getMessage()).isEqualTo("加载推荐商品失败");
    }

    private static Product product(Long id, String name, String price) {
        Product product = new Product();
        product.setId(id);
        product.setShopId(SHOP_ID);
        product.setName(name);
        product.setPrice(new BigDecimal(price));
        product.setStatus(1);
        return product;
    }
}
