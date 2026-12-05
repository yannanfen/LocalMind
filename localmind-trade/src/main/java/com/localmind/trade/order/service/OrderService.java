package com.localmind.trade.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponUseResult;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.dto.StockLine;
import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.entity.OrderItem;
import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OrderItemMapper;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.TradeStatus;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 普通订单下单。
 *
 * <p><b>下单顺序</b>（与《详细设计》§3.4 一致）：校验店铺营业 → 校验商品属于本店且在售 →
 * 按 {@code productId} 升序扣减库存 → 计算金额并锁定券 → 生成订单号 → 写订单/明细/Outbox →
 * 写入 Redis 支付超时 ZSet。任一 DB 写失败都会由 {@link Transactional} 整体回滚。
 *
 * <p><b>金额不信任客户端</b>：单价一律取 {@code product.price} 的数据库快照，
 * {@code totalAmount = Σ price * quantity}；用券时 {@code discountAmount} 由
 * {@link CouponService#lockForUse(Long, Long, Long, BigDecimal)} 计算并已收敛上限，
 * {@code payAmount} 再做一次 {@code total - discount} 的下限保护（不小于 0.01 元）。
 *
 * <p><b>Redis 与事务的边界</b>：ZSet 写入在数据库写之后、仍在事务方法内执行。若后续提交阶段
 * 失败（如数据库连接中断），数据库回滚而 ZSet 条目无法随事务回滚，会留下指向不存在订单的
 * 成员；这是有意的取舍——超时任务 {@code OrderTimeoutJob}（TR-24）扫描到该成员时会因订单
 * 不存在而直接移除，不会重复关单，也不会产生业务副作用。
 */
@Service
public class OrderService {

    /** 支付超时 ZSet：member=orderNo，score=expireAt 在 Asia/Shanghai 的 epoch 秒。 */
    public static final String ORDER_EXPIRE_KEY = "order:expire";

    /** 订单支付有效期（分钟）。 */
    private static final int EXPIRE_MINUTES = 15;

    /** 实付金额下限：抵扣后至少支付 0.01 元，避免 0 元单。 */
    private static final BigDecimal MIN_PAY_AMOUNT = new BigDecimal("0.01");

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** Outbox 负载中的时间统一用可读字符串，避免绑定方依赖 Jackson JavaTimeModule。 */
    private static final DateTimeFormatter PAYLOAD_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String AGGREGATE_TYPE_ORDER = "ORDER";

    private static final String EVENT_TYPE_ORDER_CREATED = "ORDER_CREATED";

    private static final String OUTBOX_STATUS_NEW = "NEW";

    private final ShopService shopService;
    private final ProductMapper productMapper;
    private final StockService stockService;
    private final CouponService couponService;
    private final OrderNoGenerator orderNoGenerator;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final OutboxEventMapper outboxEventMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;

    public OrderService(ShopService shopService,
                        ProductMapper productMapper,
                        StockService stockService,
                        CouponService couponService,
                        OrderNoGenerator orderNoGenerator,
                        OrderMapper orderMapper,
                        OrderItemMapper orderItemMapper,
                        OutboxEventMapper outboxEventMapper,
                        StringRedisTemplate stringRedisTemplate,
                        ObjectMapper objectMapper) {
        this.shopService = shopService;
        this.productMapper = productMapper;
        this.stockService = stockService;
        this.couponService = couponService;
        this.orderNoGenerator = orderNoGenerator;
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.outboxEventMapper = outboxEventMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 创建普通订单。
     *
     * @param userId 当前登录用户
     * @param req    下单请求
     * @return 订单详情（含明细快照）
     * @throws BizException {@code PARAM_INVALID} 入参缺失或数量非法；
     *                      {@code CONFLICT} 商品不存在/下架/跨店、库存不足或券不可用；
     *                      {@code NOT_FOUND} 店铺不存在或已歇业
     */
    @Transactional
    public OrderResponse create(Long userId, CreateOrderRequest req) {
        validateRequest(req);
        shopService.requireOpen(req.shopId());

        Map<Long, Product> products = loadAndValidateProducts(req);
        // 显式按 productId 升序传参：StockService 内部也会排序，这里保证调用契约直观可见
        List<StockLine> lines = req.items().stream()
                .map(item -> new StockLine(item.productId(), item.quantity()))
                .sorted(Comparator.comparing(StockLine::productId))
                .toList();
        stockService.deduct(lines);

        BigDecimal total = calculateTotal(req.items(), products);
        BigDecimal discount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        if (req.couponId() != null) {
            CouponUseResult couponUse = couponService.lockForUse(
                    userId, req.couponId(), req.shopId(), total);
            if (couponUse.discountAmount() != null) {
                discount = couponUse.discountAmount().setScale(2, RoundingMode.HALF_UP);
            }
        }
        BigDecimal pay = total.subtract(discount).setScale(2, RoundingMode.HALF_UP);
        if (pay.compareTo(MIN_PAY_AMOUNT) < 0) {
            pay = MIN_PAY_AMOUNT;
        }

        // 统一用业务时区取墙钟时间：expire_at 按 Asia/Shanghai 落库，ZSet 的 epoch 秒也由同一墙钟换算
        LocalDateTime now = LocalDateTime.now(ZONE);
        LocalDateTime expireAt = now.plusMinutes(EXPIRE_MINUTES);
        String orderNo = orderNoGenerator.next();

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setShopId(req.shopId());
        order.setTotalAmount(total);
        order.setDiscountAmount(discount);
        order.setPayAmount(pay);
        order.setCouponId(req.couponId());
        order.setStatus(OrderStatus.CREATED);
        order.setExpireAt(expireAt);
        order.setVersion(0);
        orderMapper.insert(order);

        List<OrderItem> orderItems = new ArrayList<>();
        for (CreateOrderRequest.Item line : req.items()) {
            Product product = products.get(line.productId());
            BigDecimal amount = product.getPrice()
                    .multiply(BigDecimal.valueOf(line.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);

            OrderItem orderItem = new OrderItem();
            orderItem.setOrderId(order.getId());
            orderItem.setProductId(product.getId());
            orderItem.setProductName(product.getName());
            orderItem.setPrice(product.getPrice());
            orderItem.setQuantity(line.quantity());
            orderItem.setAmount(amount);
            orderItemMapper.insert(orderItem);
            orderItems.add(orderItem);
        }

        // 订单 ID 已生成，回填券的 order_id 供取消订单时按订单精确回退
        if (req.couponId() != null) {
            couponService.bindOrder(req.couponId(), order.getId());
        }

        outboxEventMapper.insert(buildOrderCreatedEvent(order));

        long expireScore = expireAt.atZone(ZONE).toEpochSecond();
        stringRedisTemplate.opsForZSet().add(ORDER_EXPIRE_KEY, orderNo, (double) expireScore);

        return OrderResponse.from(order, orderItems);
    }

    /** 参数形状校验：放在查库之前，空 items 不产生任何 DB 交互。 */
    private void validateRequest(CreateOrderRequest req) {
        if (req == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "下单请求不能为空");
        }
        if (req.shopId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "店铺 ID 不能为空");
        }
        if (req.items() == null || req.items().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单商品不能为空");
        }
        for (CreateOrderRequest.Item item : req.items()) {
            if (item == null || item.productId() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "商品 ID 不能为空");
            }
            if (item.quantity() == null || item.quantity() < 1) {
                throw new BizException(ErrorCode.PARAM_INVALID, "购买数量必须大于 0");
            }
        }
    }

    /**
     * 批量回查商品并校验：必须存在、属于本店、在售。
     *
     * <p>缺失、下架、跨店统一返回相同文案，避免客户端探测其他店铺的商品是否存在。
     */
    private Map<Long, Product> loadAndValidateProducts(CreateOrderRequest req) {
        List<Long> ids = req.items().stream()
                .map(CreateOrderRequest.Item::productId)
                .distinct()
                .toList();
        List<Product> found = productMapper.selectBatchIds(ids);
        Map<Long, Product> products = (found == null ? List.<Product>of() : found).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (left, right) -> left));

        if (products.size() < ids.size()) {
            throw new BizException(ErrorCode.CONFLICT, "商品不存在或已下架");
        }
        for (CreateOrderRequest.Item item : req.items()) {
            Product product = products.get(item.productId());
            if (product == null
                    || !Integer.valueOf(TradeStatus.PRODUCT_ON_SHELF).equals(product.getStatus())
                    || !req.shopId().equals(product.getShopId())
                    || product.getPrice() == null
                    || product.getName() == null) {
                throw new BizException(ErrorCode.CONFLICT, "商品不存在或已下架");
            }
        }
        return products;
    }

    /** 合计 = Σ 数据库单价 * 数量，保留 2 位（HALF_UP）。 */
    private BigDecimal calculateTotal(List<CreateOrderRequest.Item> items, Map<Long, Product> products) {
        BigDecimal total = BigDecimal.ZERO;
        for (CreateOrderRequest.Item item : items) {
            Product product = products.get(item.productId());
            total = total.add(product.getPrice().multiply(BigDecimal.valueOf(item.quantity())));
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 构造 {@code ORDER_CREATED} 发件箱事件。
     *
     * <p>负载字段均为下游可直接消费的原始值；{@code expireAt} 用字符串，避免序列化依赖
     * JavaTimeModule。序列化失败属于不可恢复的编程错误（负载只含基本类型）。
     */
    private OutboxEvent buildOrderCreatedEvent(Order order) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", order.getOrderNo());
        payload.put("userId", order.getUserId());
        payload.put("shopId", order.getShopId());
        payload.put("totalAmount", order.getTotalAmount());
        payload.put("discountAmount", order.getDiscountAmount());
        payload.put("payAmount", order.getPayAmount());
        payload.put("couponId", order.getCouponId());
        payload.put("expireAt", order.getExpireAt().format(PAYLOAD_TIME_FORMAT));

        OutboxEvent event = new OutboxEvent();
        event.setAggregateType(AGGREGATE_TYPE_ORDER);
        event.setAggregateId(order.getOrderNo());
        event.setEventType(EVENT_TYPE_ORDER_CREATED);
        event.setPayload(toJson(payload));
        event.setStatus(OUTBOX_STATUS_NEW);
        event.setRetryCount(0);
        return event;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("ORDER_CREATED 事件序列化失败", exception);
        }
    }
}
