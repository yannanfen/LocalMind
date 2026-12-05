package com.localmind.trade.seckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.dto.StockLine;
import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.entity.OrderItem;
import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OrderItemMapper;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import com.localmind.trade.order.service.OrderNoGenerator;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.order.service.StockService;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.entity.SeckillOrder;
import com.localmind.trade.seckill.mapper.SeckillOrderMapper;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.support.SeckillOrderStatus;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 秒杀异步落单：消费者收到 {@code (activityId, userId)} 后，在一个事务里补齐订单侧的全部写入。
 *
 * <p><b>为什么不在抢购接口里同步落单</b>：接口路径只有 Lua 原子扣减 + 一次 Kafka 投递，
 * 写库压力被削峰到消费者侧，Redis 与 DB 的库存差异由“Redis 先扣、DB 后扣”的补偿链路兜底
 * （TR-36）。
 *
 * <p><b>幂等分三层</b>：
 * <ol>
 *   <li>消息级——同一 {@code (activityId, userId)} 的 {@code seckill_order} 已存在时直接返回，
 *       重复投递不产生任何副作用；</li>
 *   <li>并发级——两笔消息同时通过第 1 层时，先插 {@code seckill_order}，由
 *       {@code uk_activity_user} 唯一键裁决，冲突方捕获 {@link DuplicateKeyException} 后静默返回；</li>
 *   <li>消费级——业务失败（活动结束、库存不足）由消费者 ack 丢弃，见 {@code SeckillOrderConsumer}。</li>
 * </ol>
 *
 * <p><b>写入顺序：先唯一键、再扣库存</b>。{@code seckill_order} 是整条链路的幂等锚点，且是
 * {@code uk_activity_user} 的宿主；放在最前面，唯一键冲突时事务内还没有任何库存/订单写入，
 * 直接 return 即可，不会留下孤儿订单、孤儿明细或已扣未用的库存。后续任一步失败（库存不足、
 * 商品被删）都会由 {@link Transactional} 把这条 {@code seckill_order} 一起回滚，消息重试时
 * 重新从空状态开始。
 *
 * <p><b>时间窗宽限</b>：允许 {@code endAt} 之后 10 分钟内到达的“迟到消息”落单——这些用户
 * 是在活动期内抢到的，只是排队/重试把消息延后了；超过宽限才 {@code CONFLICT("活动已结束")}。
 * 状态只拒绝 {@code OFFLINE}，不拒绝 {@code ENDED}，否则定时任务把活动置为结束后宽限期就失效了。
 *
 * <p><b>金额只信数据库</b>：单价取 {@code seckill_activity.seckill_price} 快照，不让消息体
 * 携带价格；{@code discountAmount=0}（秒杀不叠加券），{@code payAmount=totalAmount}。
 * 订单/明细/Outbox/ZSet 的字段约定与 {@link OrderService#create} 完全一致，超时关单任务
 * （TR-24）无需区分订单来源。
 */
@Service
public class SeckillOrderService {

    /** 秒杀每人限购 1 件，DB 库存按件扣减。 */
    private static final int QUANTITY = 1;

    /** 订单支付有效期（分钟），与 {@link OrderService} 保持一致。 */
    private static final int EXPIRE_MINUTES = 15;

    /** 迟到消息的宽限窗口（分钟）：超过 {@code endAt} 这么久才拒绝落单。 */
    private static final int LATE_TOLERANCE_MINUTES = 10;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter PAYLOAD_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String AGGREGATE_TYPE_ORDER = "ORDER";

    private static final String EVENT_TYPE_ORDER_CREATED = "ORDER_CREATED";

    private static final String OUTBOX_STATUS_NEW = "NEW";

    private static final String MSG_MESSAGE_INVALID = "秒杀订单消息不完整";

    private static final String MSG_ACTIVITY_ENDED = "活动已结束";

    private static final String MSG_PRODUCT_UNAVAILABLE = "商品不存在或已下架";

    private static final BigDecimal ZERO_AMOUNT = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    private static final Logger log = LoggerFactory.getLogger(SeckillOrderService.class);

    private final SeckillService seckillService;

    private final SeckillOrderMapper seckillOrderMapper;

    private final ProductMapper productMapper;

    private final StockService stockService;

    private final OrderNoGenerator orderNoGenerator;

    private final OrderMapper orderMapper;

    private final OrderItemMapper orderItemMapper;

    private final OutboxEventMapper outboxEventMapper;

    private final StringRedisTemplate stringRedisTemplate;

    private final ObjectMapper objectMapper;

    public SeckillOrderService(SeckillService seckillService,
                               SeckillOrderMapper seckillOrderMapper,
                               ProductMapper productMapper,
                               StockService stockService,
                               OrderNoGenerator orderNoGenerator,
                               OrderMapper orderMapper,
                               OrderItemMapper orderItemMapper,
                               OutboxEventMapper outboxEventMapper,
                               StringRedisTemplate stringRedisTemplate,
                               ObjectMapper objectMapper) {
        this.seckillService = seckillService;
        this.seckillOrderMapper = seckillOrderMapper;
        this.productMapper = productMapper;
        this.stockService = stockService;
        this.orderNoGenerator = orderNoGenerator;
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.outboxEventMapper = outboxEventMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 由秒杀排队消息创建订单，重复消息幂等。
     *
     * <p>整个方法在一个事务内：任一步抛异常都会回滚已写入的 {@code seckill_order}、订单、
     * 明细、Outbox 与库存扣减，消息重试时可安全重放。
     *
     * @param message 活动与用户
     * @throws BizException {@code PARAM_INVALID} 消息字段缺失；
     *                      {@code NOT_FOUND} 活动不存在；
     *                      {@code CONFLICT} 活动已下线/超时、商品不可用、DB 库存不足
     */
    @Transactional
    public void createFromMessage(SeckillOrderMessage message) {
        if (message == null || message.activityId() == null || message.userId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, MSG_MESSAGE_INVALID);
        }
        Long activityId = message.activityId();
        Long userId = message.userId();

        SeckillActivity activity = seckillService.require(activityId);

        // 幂等第 1 层：已落过单的消息（Kafka 至少一次语义、重试、重复投递）直接返回，
        // 不重复扣库存、不重复写 Outbox、不重复加 ZSet
        if (findSeckillOrder(activityId, userId) != null) {
            log.debug("秒杀订单已存在，忽略重复消息：activityId={}, userId={}", activityId, userId);
            return;
        }

        LocalDateTime now = LocalDateTime.now(ZONE);
        requireWithinGracePeriod(activity, now);

        BigDecimal price = activity.getSeckillPrice().setScale(2, RoundingMode.HALF_UP);
        String orderNo = orderNoGenerator.next();

        // 幂等第 2 层：先抢唯一键。并发重复消息在这里失败，此时事务内还没有任何其它写入
        try {
            seckillOrderMapper.insert(newSeckillOrder(activityId, userId, orderNo));
        } catch (DuplicateKeyException exception) {
            // seckill_order 上只有 uk_activity_user 一个唯一键，冲突必然来自同活动同用户的并发消息。
            // 冲突方的行可能尚未提交，REPEATABLE READ 快照下本事务读不到它，因此查不到也照样静默返回：
            // “查得到”只用于把日志写得更准确，不影响幂等结论
            SeckillOrder existing = findSeckillOrder(activityId, userId);
            log.debug("秒杀订单唯一键冲突，按重复消息处理：activityId={}, userId={}, visible={}",
                    activityId, userId, existing != null);
            return;
        }

        // 秒杀商品每人 1 件；DB 库存不足抛 CONFLICT，事务回滚包含上面那条 seckill_order
        stockService.deduct(List.of(new StockLine(activity.getProductId(), QUANTITY)));

        Product product = productMapper.selectById(activity.getProductId());
        if (product == null) {
            throw new BizException(ErrorCode.CONFLICT, MSG_PRODUCT_UNAVAILABLE);
        }

        LocalDateTime expireAt = now.plusMinutes(EXPIRE_MINUTES);
        Order order = newOrder(activity, userId, orderNo, price, expireAt);
        orderMapper.insert(order);

        orderItemMapper.insert(newOrderItem(order.getId(), product, price));

        // 支付超时 ZSet：与普通订单共用 order:expire，score=expireAt 的 epoch 秒
        long expireScore = expireAt.atZone(ZONE).toEpochSecond();
        stringRedisTemplate.opsForZSet().add(OrderService.ORDER_EXPIRE_KEY, orderNo, (double) expireScore);

        outboxEventMapper.insert(buildOrderCreatedEvent(order));

        log.info("秒杀订单落库成功：activityId={}, userId={}, orderNo={}", activityId, userId, orderNo);
    }

    /** 幂等第 1/2 层共用的存在性查询；{@code uk_activity_user} 保证至多一条。 */
    private SeckillOrder findSeckillOrder(Long activityId, Long userId) {
        return seckillOrderMapper.selectOne(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getActivityId, activityId)
                .eq(SeckillOrder::getUserId, userId));
    }

    /**
     * 活动可落单的判定：只拒绝已下线（{@code OFFLINE}）与超过 {@code endAt + 10min} 的活动。
     *
     * <p>不校验 {@code startAt}：消息只可能由抢购成功产生，而接口侧已校验开始时间；
     * 消费者追历史消息时也没有“重新开始”的语义。
     */
    private void requireWithinGracePeriod(SeckillActivity activity, LocalDateTime now) {
        if (Integer.valueOf(SeckillStatus.OFFLINE).equals(activity.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, MSG_ACTIVITY_ENDED);
        }
        LocalDateTime endAt = activity.getEndAt();
        if (endAt == null || now.isAfter(endAt.plusMinutes(LATE_TOLERANCE_MINUTES))) {
            throw new BizException(ErrorCode.CONFLICT, MSG_ACTIVITY_ENDED);
        }
    }

    private SeckillOrder newSeckillOrder(Long activityId, Long userId, String orderNo) {
        SeckillOrder seckillOrder = new SeckillOrder();
        seckillOrder.setActivityId(activityId);
        seckillOrder.setUserId(userId);
        seckillOrder.setOrderNo(orderNo);
        seckillOrder.setStatus(SeckillOrderStatus.CREATED);
        return seckillOrder;
    }

    private Order newOrder(SeckillActivity activity,
                           Long userId,
                           String orderNo,
                           BigDecimal price,
                           LocalDateTime expireAt) {
        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setShopId(activity.getShopId());
        order.setTotalAmount(price);
        // 秒杀价不与券叠加：无优惠、实付=秒杀价
        order.setDiscountAmount(ZERO_AMOUNT);
        order.setPayAmount(price);
        order.setCouponId(null);
        order.setStatus(OrderStatus.CREATED);
        order.setExpireAt(expireAt);
        order.setVersion(0);
        return order;
    }

    private OrderItem newOrderItem(Long orderId, Product product, BigDecimal price) {
        OrderItem orderItem = new OrderItem();
        orderItem.setOrderId(orderId);
        orderItem.setProductId(product.getId());
        orderItem.setProductName(product.getName());
        orderItem.setPrice(price);
        orderItem.setQuantity(QUANTITY);
        orderItem.setAmount(price.multiply(BigDecimal.valueOf(QUANTITY))
                .setScale(2, RoundingMode.HALF_UP));
        return orderItem;
    }

    /** {@code ORDER_CREATED} 发件箱事件，负载字段与 {@link OrderService} 同源同序。 */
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

    private String toJson(Map<String, Object> payload, String eventType) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(eventType + " 事件序列化失败", exception);
        }
    }
}
