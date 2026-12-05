package com.localmind.trade.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponUseResult;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.OrderBrief;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * 普通订单：下单、详情、我的订单与取消。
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
 * <p><b>归属校验</b>：订单只按 {@code order_no} 查询，再在内存中比对 {@code user_id}；
 * 不存在、非本人统一返回 {@code NOT_FOUND("订单不存在")}，不区分“不存在”和“不是你的”，
 * 避免通过错误信息探测他人订单。
 *
 * <p><b>取消的并发控制</b>：先校验拥有者与状态，再用 {@code WHERE id=? AND status='CREATED'}
 * 条件更新抢占取消权；影响行数为 0 时重查，已 {@code CANCELLED} 视为幂等成功（重复点击、
 * 超时关单并发），其他状态抛 {@code CONFLICT("订单状态已变更")}。库存回补、券释放、
 * ZSet 移除与 Outbox 只在抢占成功后执行一次。
 *
 * <p><b>超时关单与支付回调</b>：{@link #cancelInternal(String, String)} 复用同一条件更新与副作用，
 * 但订单不存在/状态已变更时静默返回，供 {@code OrderTimeoutJob} 调用；{@link #markPaid(String, String)}
 * 用 {@code WHERE order_no=? AND status='CREATED'} 完成 {@code CREATED -> PAID}，重复回调幂等。
 *
 * <p><b>Redis 与事务的边界</b>：ZSet 写入/移除在数据库写之后、仍在事务方法内执行。若后续提交阶段
 * 失败（如数据库连接中断），数据库回滚而 ZSet 变更无法随事务回滚，会留下与订单状态不一致的
 * 成员；这是有意的取舍——超时任务 {@code OrderTimeoutJob}（TR-24）扫描到该成员时会按订单
 * 当前状态幂等处理，不会重复关单，也不会产生业务副作用。
 */
@Service
public class OrderService {

    /** 支付超时 ZSet：member=orderNo，score=expireAt 在 Asia/Shanghai 的 epoch 秒。 */
    public static final String ORDER_EXPIRE_KEY = "order:expire";

    /** 订单支付有效期（分钟）。 */
    private static final int EXPIRE_MINUTES = 15;

    /** 实付金额下限：抵扣后至少支付 0.01 元，避免 0 元单。 */
    private static final BigDecimal MIN_PAY_AMOUNT = new BigDecimal("0.01");

    /** 我的订单分页大小上限，防止单次请求拉取过多订单。 */
    private static final int MAX_PAGE_SIZE = 100;

    private static final int MIN_PAGE_SIZE = 1;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** Outbox 负载中的时间统一用可读字符串，避免绑定方依赖 Jackson JavaTimeModule。 */
    private static final DateTimeFormatter PAYLOAD_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String AGGREGATE_TYPE_ORDER = "ORDER";

    private static final String EVENT_TYPE_ORDER_CREATED = "ORDER_CREATED";

    private static final String EVENT_TYPE_ORDER_CANCELLED = "ORDER_CANCELLED";

    private static final String EVENT_TYPE_ORDER_PAID = "ORDER_PAID";

    /** 用户主动取消的 Outbox 事件原因；超时关单（TR-24）会传 {@code TIMEOUT}。 */
    private static final String CANCEL_REASON_USER = "USER_CANCEL";

    /** 超时关单的取消原因，公开给 {@code OrderTimeoutJob} 复用，避免字面量散落。 */
    public static final String CANCEL_REASON_TIMEOUT = "TIMEOUT";

    private static final String OUTBOX_STATUS_NEW = "NEW";

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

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

    /**
     * 订单详情：仅本人可见。
     *
     * <p>先按订单号查主表，再比对 {@code user_id}；不存在与非本人统一返回
     * {@code NOT_FOUND("订单不存在")}，且在归属校验通过前不查明细，避免泄露他人订单的商品信息。
     *
     * @param userId  当前登录用户
     * @param orderNo 业务订单号
     * @return 订单详情（含明细快照）
     * @throws BizException {@code NOT_FOUND} 订单不存在或不属于当前用户
     */
    public OrderResponse detail(Long userId, String orderNo) {
        Order order = requireOwnOrder(userId, orderNo);
        return OrderResponse.from(order, loadOrderItems(order.getId()));
    }

    /**
     * 我的订单：仅本人，{@code status} 可选，按 {@code id} 倒序（新单在前）。
     *
     * <p>{@code size} 收敛到 {@code [1, 100]}，避免负数分页或一次拉取过多数据。
     *
     * @param userId 当前登录用户
     * @param status 订单状态过滤，为 {@code null} 时返回全部状态
     * @param page   页码，从 1 开始
     * @param size   每页条数
     * @return 订单摘要分页
     */
    public PageResult<OrderBrief> pageMine(Long userId, String status, int page, int size) {
        int boundedSize = Math.min(Math.max(size, MIN_PAGE_SIZE), MAX_PAGE_SIZE);
        Page<Order> pager = new Page<>(page, boundedSize);
        orderMapper.selectPage(pager, new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(status != null, Order::getStatus, status)
                .orderByDesc(Order::getId));
        return PageResult.of(pager, OrderBrief::from);
    }

    /**
     * 用户取消订单：状态机 + 回补库存 + 释放券 + 移除超时 ZSet + 写 Outbox。
     *
     * <p>并发控制见类注释：条件更新抢占成功才执行副作用；影响 0 行时重查，若已被并发取消则
     * 静默返回，保证重复取消幂等（TC-ORDER-07），不会重复回补库存。
     *
     * <p>已处于 {@code CANCELLED} 的订单直接静默返回：顺序重复调用同样命中 TC-ORDER-07 的
     * 幂等要求；{@code PAID}/{@code COMPLETED} 等非法状态返回
     * {@code CONFLICT("订单状态已变更")}（TC-ORDER-10）。
     *
     * @param userId  当前登录用户
     * @param orderNo 业务订单号
     * @throws BizException {@code NOT_FOUND} 订单不存在或不属于当前用户；
     *                      {@code CONFLICT} 状态不是 {@code CREATED}
     */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order order = requireOwnOrder(userId, orderNo);
        if (OrderStatus.CANCELLED.equals(order.getStatus())) {
            // 已取消：幂等返回，绝不能再次回补库存/释放券
            return;
        }
        if (!OrderStatus.CREATED.equals(order.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "订单状态已变更");
        }

        // 条件更新是取消权的唯一裁决点：并发取消/超时关单只有一方能把 CREATED 改成 CANCELLED
        int updated = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, OrderStatus.CREATED)
                .set(Order::getStatus, OrderStatus.CANCELLED)
                .set(Order::getCancelledAt, LocalDateTime.now(ZONE)));
        if (updated == 0) {
            Order latest = orderMapper.selectById(order.getId());
            if (latest != null && OrderStatus.CANCELLED.equals(latest.getStatus())) {
                return;
            }
            throw new BizException(ErrorCode.CONFLICT, "订单状态已变更");
        }

        finishCancel(order, CANCEL_REASON_USER);
    }

    /**
     * 超时关单（TR-24）：由 {@code OrderTimeoutJob} 每 30 秒调用，没有登录用户上下文。
     *
     * <p><b>不抛业务异常</b>：订单不存在、已取消、已支付/已完成都直接返回。扫描任务拿到的是
     * Redis 里的历史成员，可能与数据库状态不一致（见类注释“Redis 与事务的边界”）；若这里抛
     * {@code CONFLICT}，30 秒一轮的任务会持续报错。任务侧无论结果如何都会移除 ZSet 成员。
     *
     * <p><b>并发控制与 {@link #cancel(Long, String)} 相同</b>：预读状态只做快速过滤，
     * {@code WHERE id=? AND status='CREATED'} 的条件更新才是取消权的唯一裁决点，抢占成功才执行
     * {@link #finishCancel(Order, String)}，保证回补库存/释放券/写 Outbox 不会重复。
     *
     * @param orderNo 业务订单号，空值直接返回
     * @param reason  取消原因，原样写入 {@code ORDER_CANCELLED} 事件负载（超时为 {@code TIMEOUT}）
     */
    @Transactional
    public void cancelInternal(String orderNo, String reason) {
        if (orderNo == null || orderNo.isBlank()) {
            return;
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo));
        if (order == null || !OrderStatus.CREATED.equals(order.getStatus())) {
            // 订单不存在，或已取消/已支付：超时关单无事可做，静默返回
            return;
        }

        int updated = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, OrderStatus.CREATED)
                .set(Order::getStatus, OrderStatus.CANCELLED)
                .set(Order::getCancelledAt, LocalDateTime.now(ZONE)));
        if (updated == 0) {
            // 预读之后被用户取消或支付回调抢先：重查仅为区分“已取消（幂等）”与“已支付（放行）”，两种都不产生副作用
            Order latest = orderMapper.selectById(order.getId());
            if (latest == null || !OrderStatus.CANCELLED.equals(latest.getStatus())) {
                log.debug("超时关单跳过 orderNo={}：状态已变更为 {}",
                        orderNo, latest == null ? "UNKNOWN" : latest.getStatus());
            }
            return;
        }

        finishCancel(order, reason);
    }

    /**
     * 支付成功回调的订单状态流转 {@code CREATED -> PAID}（TR-25）。
     *
     * <p><b>幂等</b>：条件更新 {@code WHERE order_no=? AND status='CREATED'} 是唯一裁决点，与用户取消/
     * 超时关单并发时只有一方能成功。影响 0 行时重查：已是 {@code PAID} 视为重复回调，直接返回且
     * 不重复写 Outbox；订单不存在返回 {@code NOT_FOUND}；其余状态（{@code CANCELLED}/{@code COMPLETED}）
     * 返回 {@code CONFLICT("订单状态已变更")}，保证“已取消订单回调不置 PAID”。
     *
     * <p>ZSet 成员的清理不在这里做：支付回调方在成功后移除；即使漏删，{@code OrderTimeoutJob}
     * 扫到非 {@code CREATED} 的订单也会清掉成员且不产生副作用。
     *
     * @param orderNo 业务订单号
     * @param payNo   支付流水号，写入 {@code ORDER_PAID} 事件负载
     * @throws BizException {@code NOT_FOUND} 订单不存在；{@code CONFLICT} 状态不是 {@code CREATED}
     */
    @Transactional
    public void markPaid(String orderNo, String payNo) {
        LocalDateTime paidAt = LocalDateTime.now(ZONE);
        int updated = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getOrderNo, orderNo)
                .eq(Order::getStatus, OrderStatus.CREATED)
                .set(Order::getStatus, OrderStatus.PAID)
                .set(Order::getPaidAt, paidAt));
        if (updated == 0) {
            Order latest = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, orderNo));
            if (latest == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
            }
            if (OrderStatus.PAID.equals(latest.getStatus())) {
                // 重复回调：幂等成功，不重复发 ORDER_PAID
                return;
            }
            throw new BizException(ErrorCode.CONFLICT, "订单状态已变更");
        }

        outboxEventMapper.insert(buildOrderPaidEvent(orderNo, payNo, paidAt));
    }

    /**
     * 取消成功后的公共副作用，供用户取消（TR-23）与超时关单 {@code cancelInternal}
     * （TR-24）复用。
     *
     * <p><b>调用前提</b>：调用方已通过条件更新把订单置为 {@code CANCELLED}，本方法不再校验状态，
     * 只负责回补库存、释放券、移除 ZSet 与写 {@code ORDER_CANCELLED} 事件，避免重复执行。
     */
    private void finishCancel(Order order, String reason) {
        // 逐条回补：productMapper.restoreStock 不校验在售状态，商品下架后也应归还库存
        for (OrderItem item : loadOrderItems(order.getId())) {
            productMapper.restoreStock(item.getProductId(), item.getQuantity());
        }
        if (order.getCouponId() != null) {
            couponService.release(order.getCouponId(), order.getId());
        }
        stringRedisTemplate.opsForZSet().remove(ORDER_EXPIRE_KEY, order.getOrderNo());
        outboxEventMapper.insert(buildOrderCancelledEvent(order, reason));
    }

    /** 按订单号查主表并校验归属；不存在或非本人统一 {@code NOT_FOUND("订单不存在")}。 */
    private Order requireOwnOrder(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo));
        if (order == null || userId == null || !userId.equals(order.getUserId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        return order;
    }

    /** 查订单明细；MyBatis-Plus 正常返回空集合，这里兜底 null 避免 NPE。 */
    private List<OrderItem> loadOrderItems(Long orderId) {
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        return items == null ? List.of() : items;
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
        event.setPayload(toJson(payload, EVENT_TYPE_ORDER_CREATED));
        event.setStatus(OUTBOX_STATUS_NEW);
        event.setRetryCount(0);
        return event;
    }

    /**
     * 构造 {@code ORDER_CANCELLED} 发件箱事件。
     *
     * <p>负载只带下游关单/退款需要的键：订单号、取消原因（{@code USER_CANCEL} 或超时关单的
     * {@code TIMEOUT}）、下单用户。超时关单没有操作者，{@code userId} 仍取下单人，便于下游按用户
     * 定位；{@code reason} 由调用方原样传入。序列化失败同样属于不可恢复的编程错误。
     */
    private OutboxEvent buildOrderCancelledEvent(Order order, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", order.getOrderNo());
        payload.put("reason", reason);
        payload.put("userId", order.getUserId());

        OutboxEvent event = new OutboxEvent();
        event.setAggregateType(AGGREGATE_TYPE_ORDER);
        event.setAggregateId(order.getOrderNo());
        event.setEventType(EVENT_TYPE_ORDER_CANCELLED);
        event.setPayload(toJson(payload, EVENT_TYPE_ORDER_CANCELLED));
        event.setStatus(OUTBOX_STATUS_NEW);
        event.setRetryCount(0);
        return event;
    }

    /**
     * 构造 {@code ORDER_PAID} 发件箱事件。
     *
     * <p>负载只带支付回调消费方需要的三个键（TR-25）：订单号、支付流水号、支付时间字符串。
     * 时间统一格式化为 {@code yyyy-MM-dd HH:mm:ss}，避免下游依赖 Jackson 的 JavaTimeModule。
     */
    private OutboxEvent buildOrderPaidEvent(String orderNo, String payNo, LocalDateTime paidAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", orderNo);
        payload.put("payNo", payNo);
        payload.put("paidAt", paidAt.format(PAYLOAD_TIME_FORMAT));

        OutboxEvent event = new OutboxEvent();
        event.setAggregateType(AGGREGATE_TYPE_ORDER);
        event.setAggregateId(orderNo);
        event.setEventType(EVENT_TYPE_ORDER_PAID);
        event.setPayload(toJson(payload, EVENT_TYPE_ORDER_PAID));
        event.setStatus(OUTBOX_STATUS_NEW);
        event.setRetryCount(0);
        return event;
    }

    private String toJson(Map<String, Object> payload, String eventType) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(eventType + " 事件序列化失败", exception);
        }
    }
}
