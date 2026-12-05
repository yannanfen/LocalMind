package com.localmind.trade.facade;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.support.TradeStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * {@link TradeFacade} 实现（TR-45）。
 *
 * <p>只做三件事：复用既有服务/ Mapper 查询、转换成门面 DTO、把未预期异常统一包成
 * {@link BizException}({@code INTERNAL})。业务异常（如订单不存在）原样透传，保留调用方
 * 需要的错误码。
 *
 * <p>推荐商品直接查 {@link ProductMapper} 而不是走 {@code ProductService.pageByShop}：
 * 后者要求店铺处于营业状态并返回分页结构，而推荐只关心“该店在售商品”，用一条
 * {@code ORDER BY id DESC LIMIT n} 更直接，也避免把“店铺打烊”放大成推荐失败。
 */
@Service
public class TradeFacadeImpl implements TradeFacade {

    /** 推荐数量下限。 */
    static final int MIN_RECOMMEND_LIMIT = 1;

    /** 推荐数量上限：一次最多 20 个，避免响应体过大。 */
    static final int MAX_RECOMMEND_LIMIT = 20;

    private static final long COUPON_PAGE = 1L;

    private static final long COUPON_PAGE_SIZE = 100L;

    private static final Logger log = LoggerFactory.getLogger(TradeFacadeImpl.class);

    private final OrderService orderService;

    private final CouponService couponService;

    private final ProductMapper productMapper;

    public TradeFacadeImpl(OrderService orderService,
                           CouponService couponService,
                           ProductMapper productMapper) {
        this.orderService = Objects.requireNonNull(orderService, "orderService 不能为空");
        this.couponService = Objects.requireNonNull(couponService, "couponService 不能为空");
        this.productMapper = Objects.requireNonNull(productMapper, "productMapper 不能为空");
    }

    @Override
    public OrderBrief queryOrder(Long userId, String orderNo) {
        try {
            OrderResponse order = orderService.detail(userId, orderNo);
            return new OrderBrief(
                    order.orderNo(),
                    order.shopId(),
                    order.status(),
                    order.totalAmount(),
                    order.discountAmount(),
                    order.payAmount(),
                    order.expireAt());
        } catch (BizException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.error("门面查询订单失败：userId={}, orderNo={}", userId, orderNo, exception);
            throw new BizException(ErrorCode.INTERNAL, "查询订单失败");
        }
    }

    @Override
    public List<UserCouponResponse> listCoupons(Long userId, String status) {
        try {
            PageResult<UserCouponResponse> page =
                    couponService.mine(userId, status, COUPON_PAGE, COUPON_PAGE_SIZE);
            return page.records();
        } catch (BizException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.error("门面查询优惠券失败：userId={}, status={}", userId, status, exception);
            throw new BizException(ErrorCode.INTERNAL, "查询优惠券失败");
        }
    }

    @Override
    public List<ProductBrief> recommend(Long shopId, int limit) {
        int bounded = clampLimit(limit);
        try {
            List<Product> products = productMapper.selectList(new QueryWrapper<Product>()
                    .eq("shop_id", shopId)
                    .eq("status", TradeStatus.PRODUCT_ON_SHELF)
                    .orderByDesc("id")
                    .last("LIMIT " + bounded));
            if (products == null || products.isEmpty()) {
                return List.of();
            }
            return products.stream()
                    .map(product -> new ProductBrief(product.getId(), product.getName(), product.getPrice()))
                    .toList();
        } catch (RuntimeException exception) {
            log.error("门面加载推荐商品失败：shopId={}, limit={}", shopId, limit, exception);
            throw new BizException(ErrorCode.INTERNAL, "加载推荐商品失败");
        }
    }

    /** 把调用方传的 limit 收敛到 {@code [1, 20]}；0/负数按 1 处理，避免 SQL LIMIT 非法。 */
    static int clampLimit(int limit) {
        return Math.min(Math.max(limit, MIN_RECOMMEND_LIMIT), MAX_RECOMMEND_LIMIT);
    }
}
