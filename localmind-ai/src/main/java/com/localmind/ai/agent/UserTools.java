package com.localmind.ai.agent;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import com.localmind.trade.support.TradeStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

/**
 * 当前登录用户的 AI 工具集合（AI-27 / AI-28）。
 *
 * <p>安全边界：
 * <ul>
 *   <li>用户身份只来自 {@link ToolContext}，模型不能通过参数指定 {@code userId}；</li>
 *   <li>订单查询只允许本人订单，非本人与不存在统一返回“订单不存在或无权查看”；</li>
 *   <li>写操作 {@link #createBooking(Integer, String, String)} 只生成待确认请求，
 *       不直接写库，必须由用户通过确认接口完成。</li>
 * </ul>
 *
 * <p>该类由 {@link ToolRegistry} 按请求创建，持有本次请求的用户/店铺快照，
 * 不是 Spring 单例。
 */
public class UserTools {

    private static final Logger log = LoggerFactory.getLogger(UserTools.class);

    private static final int MAX_COUPONS = 20;
    private static final int MAX_RECOMMENDATIONS = 5;

    static final String MESSAGE_ORDER_NOT_FOUND = "订单不存在或无权查看";
    static final String MESSAGE_QUERY_FAILED = "查询失败，请稍后重试";

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Set<String> VALID_COUPON_STATUSES =
            Set.of(CouponStatus.UNUSED, CouponStatus.USED, CouponStatus.EXPIRED);

    private final ToolContext context;
    private final TradeFacade tradeFacade;
    private final ToolAuditService auditService;
    private final PendingActionService pendingActionService;
    private final ProductMapper productMapper;
    private final AiMetrics aiMetrics;

    public UserTools(Long userId, Long shopId, TradeFacade tradeFacade, ToolAuditService auditService,
                     PendingActionService pendingActionService, ProductMapper productMapper,
                     AiMetrics aiMetrics) {
        this.context = new ToolContext(userId, shopId);
        this.tradeFacade = tradeFacade;
        this.auditService = auditService;
        this.pendingActionService = pendingActionService;
        this.productMapper = productMapper;
        this.aiMetrics = aiMetrics == null ? new AiMetrics(null) : aiMetrics;
    }

    /**
     * 查询本人订单状态。
     *
     * @param orderNo 订单号
     * @return 订单状态摘要；非本人订单一律“订单不存在或无权查看”
     */
    @Tool(name = "queryOrder", description = "查询当前用户的订单状态，参数 orderNo")
    public String queryOrder(@ToolParam(description = "订单号") String orderNo) {
        long startedAt = System.nanoTime();
        Map<String, Object> arguments = Map.of("orderNo", orderNo == null ? "" : orderNo);
        if (!StringUtils.hasText(orderNo)) {
            return fail("queryOrder", arguments, "请提供订单号", startedAt);
        }
        try {
            OrderBrief order = tradeFacade.queryOrder(context.userId(), orderNo.trim());
            if (order == null) {
                return fail("queryOrder", arguments, MESSAGE_ORDER_NOT_FOUND, startedAt);
            }
            return ok("queryOrder", arguments, formatOrder(order), startedAt);
        } catch (BizException exception) {
            if (exception.getErrorCode() == ErrorCode.NOT_FOUND) {
                return fail("queryOrder", arguments, MESSAGE_ORDER_NOT_FOUND, startedAt);
            }
            log.warn("查询订单失败：orderNo={}", orderNo, exception);
            return fail("queryOrder", arguments, MESSAGE_QUERY_FAILED, startedAt);
        } catch (RuntimeException exception) {
            log.warn("查询订单异常：orderNo={}", orderNo, exception);
            return fail("queryOrder", arguments, MESSAGE_QUERY_FAILED, startedAt);
        }
    }

    /**
     * 查询本人优惠券，最多返回 20 张。
     *
     * @param status 券状态（UNUSED/USED/EXPIRED），为空表示全部
     */
    @Tool(name = "listUserCoupons", description = "查询当前用户的优惠券列表，参数 status 可选（UNUSED/USED/EXPIRED）")
    public String listUserCoupons(@ToolParam(required = false, description = "券状态，空表示全部") String status) {
        long startedAt = System.nanoTime();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("status", status == null ? "" : status);

        String normalizedStatus = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : null;
        if (normalizedStatus != null && !VALID_COUPON_STATUSES.contains(normalizedStatus)) {
            return fail("listUserCoupons", arguments, "券状态只能是 UNUSED/USED/EXPIRED", startedAt);
        }
        try {
            List<UserCouponResponse> coupons = tradeFacade.listCoupons(context.userId(), normalizedStatus);
            if (coupons == null || coupons.isEmpty()) {
                return ok("listUserCoupons", arguments, "当前没有符合条件的优惠券", startedAt);
            }
            StringBuilder builder = new StringBuilder("共 ").append(coupons.size()).append(" 张优惠券");
            if (coupons.size() > MAX_COUPONS) {
                builder.append("，以下为前 ").append(MAX_COUPONS).append(" 张");
            }
            builder.append("：");
            List<UserCouponResponse> limited = coupons.stream().limit(MAX_COUPONS).toList();
            for (int i = 0; i < limited.size(); i++) {
                builder.append('\n').append(i + 1).append(". ").append(formatCoupon(limited.get(i)));
            }
            return ok("listUserCoupons", arguments, builder.toString(), startedAt);
        } catch (BizException exception) {
            log.warn("查询优惠券失败：userId={}", context.userId(), exception);
            return fail("listUserCoupons", arguments, MESSAGE_QUERY_FAILED, startedAt);
        } catch (RuntimeException exception) {
            log.warn("查询优惠券异常：userId={}", context.userId(), exception);
            return fail("listUserCoupons", arguments, MESSAGE_QUERY_FAILED, startedAt);
        }
    }

    /**
     * 按店铺 / 预算推荐在售商品，最多 5 条。
     *
     * @param shopId 店铺 ID，为空时用当前会话店铺
     * @param budget 预算上限（元），为空表示不限
     * @param limit  返回条数，内部收敛到 [1,5]
     */
    @Tool(name = "recommendProducts", description = "按店铺和预算推荐在售商品，参数 shopId 可选、budget 可选、limit 可选")
    public String recommendProducts(
            @ToolParam(required = false, description = "店铺 ID，空表示当前会话店铺") String shopId,
            @ToolParam(required = false, description = "预算上限（元）") String budget,
            @ToolParam(required = false, description = "返回条数，最多 5") Integer limit) {
        long startedAt = System.nanoTime();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("shopId", shopId == null ? "" : shopId);
        arguments.put("budget", budget == null ? "" : budget);
        arguments.put("limit", limit == null ? "" : limit);

        Long resolvedShopId = context.shopId();
        if (StringUtils.hasText(shopId)) {
            try {
                resolvedShopId = Long.valueOf(shopId.trim());
            } catch (NumberFormatException exception) {
                return fail("recommendProducts", arguments, "店铺 ID 格式不正确", startedAt);
            }
        }
        if (resolvedShopId == null) {
            return fail("recommendProducts", arguments, "当前未关联店铺，请先选择店铺后再获取推荐", startedAt);
        }

        BigDecimal maxPrice = null;
        if (StringUtils.hasText(budget)) {
            try {
                maxPrice = new BigDecimal(budget.trim());
            } catch (NumberFormatException exception) {
                return fail("recommendProducts", arguments, "预算格式不正确，请提供数字金额", startedAt);
            }
            if (maxPrice.signum() <= 0) {
                return fail("recommendProducts", arguments, "预算需大于 0", startedAt);
            }
        }

        int size = limit == null ? MAX_RECOMMENDATIONS : Math.min(Math.max(limit, 1), MAX_RECOMMENDATIONS);
        try {
            QueryWrapper<Product> query = new QueryWrapper<Product>()
                    .eq("shop_id", resolvedShopId)
                    .eq("status", TradeStatus.PRODUCT_ON_SHELF);
            if (maxPrice != null) {
                query.le("price", maxPrice);
            }
            query.orderByDesc("id").last("LIMIT " + size);
            List<Product> products = productMapper.selectList(query);
            if (products == null || products.isEmpty()) {
                return ok("recommendProducts", arguments, "该店铺暂无符合条件的在售商品", startedAt);
            }
            StringBuilder builder = new StringBuilder("为你推荐以下商品：");
            for (int i = 0; i < products.size(); i++) {
                Product product = products.get(i);
                builder.append('\n').append(i + 1)
                        .append(". ").append(StringUtils.hasText(product.getName()) ? product.getName() : "商品")
                        .append("，价格 ").append(formatAmount(product.getPrice())).append(" 元")
                        .append("，库存 ").append(product.getStock() == null ? 0 : product.getStock()).append(" 件");
            }
            return ok("recommendProducts", arguments, builder.toString(), startedAt);
        } catch (RuntimeException exception) {
            log.warn("推荐商品失败：shopId={}", resolvedShopId, exception);
            return fail("recommendProducts", arguments, MESSAGE_QUERY_FAILED, startedAt);
        }
    }

    /**
     * 生成预约确认请求（不直接写库）。
     *
     * @param partySize 就餐人数
     * @param arriveAt  到店时间，建议 {@code yyyy-MM-dd HH:mm}
     * @param remark    备注，可为空
     */
    @Tool(name = "createBooking", description = "为当前用户生成预约确认请求（不会直接下单），参数 partySize、arriveAt、remark")
    public String createBooking(
            @ToolParam(description = "就餐人数") Integer partySize,
            @ToolParam(description = "到店时间，格式 yyyy-MM-dd HH:mm") String arriveAt,
            @ToolParam(required = false, description = "备注") String remark) {
        long startedAt = System.nanoTime();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("partySize", partySize == null ? "" : partySize);
        arguments.put("arriveAt", arriveAt == null ? "" : arriveAt);
        arguments.put("remark", remark == null ? "" : remark);
        try {
            PendingAction action = pendingActionService.create(
                    context.userId(), context.shopId(), partySize, arriveAt, remark);
            String text = "已生成预约确认请求，ID=" + action.id() + "，请用户确认后完成预约（5 分钟内有效）";
            return ok("createBooking", arguments, text, startedAt);
        } catch (BizException exception) {
            return fail("createBooking", arguments, exception.getMessage(), startedAt);
        } catch (RuntimeException exception) {
            log.warn("生成预约确认请求失败：userId={}", context.userId(), exception);
            return fail("createBooking", arguments, "生成预约确认请求失败，请稍后重试", startedAt);
        }
    }

    private String formatOrder(OrderBrief order) {
        StringBuilder builder = new StringBuilder("订单 ").append(order.orderNo())
                .append("：状态 ").append(orderStatusText(order.status()))
                .append("，应付 ").append(formatAmount(order.payAmount())).append(" 元");
        if (OrderStatus.CREATED.equals(order.status()) && order.expireAt() != null) {
            builder.append("，请于 ").append(order.expireAt().format(DATE_TIME)).append(" 前支付");
        }
        return builder.toString();
    }

    private static String formatCoupon(UserCouponResponse coupon) {
        String name = StringUtils.hasText(coupon.name()) ? coupon.name() : "优惠券";
        String rule;
        if (CouponType.DISCOUNT.equals(coupon.type()) && coupon.discountRate() != null) {
            rule = formatRate(coupon.discountRate()) + " 折";
        } else if (coupon.discountAmount() != null) {
            rule = "立减 " + formatAmount(coupon.discountAmount()) + " 元";
        } else {
            rule = "优惠";
        }
        return name + "：" + rule
                + "，门槛 " + formatAmount(coupon.thresholdAmount()) + " 元"
                + "，有效期至 " + formatDateTime(coupon.expireAt())
                + "（" + couponStatusText(coupon.status()) + "）";
    }

    private static String formatRate(BigDecimal rate) {
        return rate.multiply(BigDecimal.TEN).stripTrailingZeros().toPlainString();
    }

    private static String formatAmount(BigDecimal amount) {
        if (amount == null) {
            return "0.00";
        }
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String formatDateTime(LocalDateTime time) {
        return time == null ? "长期有效" : time.format(DATE_TIME);
    }

    private static String orderStatusText(String status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case OrderStatus.CREATED -> "待支付";
            case OrderStatus.PAID -> "已支付";
            case OrderStatus.CANCELLED -> "已取消";
            case OrderStatus.COMPLETED -> "已完成";
            default -> status;
        };
    }

    private static String couponStatusText(String status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case CouponStatus.UNUSED -> "未使用";
            case CouponStatus.USED -> "已使用";
            case CouponStatus.EXPIRED -> "已过期";
            default -> status;
        };
    }

    private String ok(String toolName, Map<String, Object> arguments, String text, long startedAt) {
        auditService.record(context, toolName, arguments, text, true, elapsedMs(startedAt));
        aiMetrics.recordToolCall(true);
        return text;
    }

    private String fail(String toolName, Map<String, Object> arguments, String text, long startedAt) {
        auditService.record(context, toolName, arguments, text, false, elapsedMs(startedAt));
        aiMetrics.recordToolCall(false);
        return text;
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000L;
    }
}
