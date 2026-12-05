package com.localmind.ai.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.agent.entity.ShopBooking;
import com.localmind.ai.agent.mapper.ShopBookingMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 写操作确认服务（AI-29）。
 *
 * <p>职责：把 AI 生成的写操作暂存为 {@link PendingAction}（Redis，5 分钟 TTL），
 * 用户确认时以 {@code SETNX ai:action:used:{id}} 做幂等门闩，成功后才落库
 * {@code shop_booking}，并把 bookingId 回写 {@code ai:action:result:{id}}，
 * 保证“重复点击确认”返回同一结果而不是重复下单。
 *
 * <p>归属校验：{@link #get(Long, String)} 对“不存在 / 非本人 / 已过期”统一返回
 * “确认请求不存在或已过期”，不泄露他人请求是否存在。
 */
@Service
public class PendingActionService {

    static final String ACTION_KEY_PREFIX = "ai:action:";
    static final String USED_KEY_PREFIX = "ai:action:used:";
    static final String RESULT_KEY_PREFIX = "ai:action:result:";

    static final Duration ACTION_TTL = Duration.ofMinutes(5);
    static final Duration USED_TTL = Duration.ofMinutes(10);

    static final String MESSAGE_NOT_FOUND = "确认请求不存在或已过期";
    static final String MESSAGE_UNAVAILABLE = "确认请求暂不可用，请稍后重试";
    static final String MESSAGE_CONFLICT = "确认请求正在处理，请稍后重试";

    private static final Logger log = LoggerFactory.getLogger(PendingActionService.class);

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final DateTimeFormatter SPACE_MINUTES = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter SPACE_SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final int MAX_PARTY_SIZE = 50;
    private static final int MAX_REMARK_LENGTH = 200;

    private final StringRedisTemplate redisTemplate;
    private final ShopBookingMapper bookingMapper;

    public PendingActionService(StringRedisTemplate redisTemplate, ShopBookingMapper bookingMapper) {
        this.redisTemplate = redisTemplate;
        this.bookingMapper = bookingMapper;
    }

    /**
     * 生成一条待确认请求（不写数据库）。
     *
     * @throws BizException 参数非法（人数/时间/备注）或 Redis 不可用
     */
    public PendingAction create(Long userId, Long shopId, Integer partySize, String arriveAt, String remark) {
        if (userId == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        if (shopId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "当前会话未关联店铺，无法预约");
        }
        if (partySize == null || partySize < 1 || partySize > MAX_PARTY_SIZE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "就餐人数需在 1~" + MAX_PARTY_SIZE + " 之间");
        }
        LocalDateTime parsedArriveAt = parseArriveAt(arriveAt);
        String normalizedRemark = normalizeRemark(remark);

        PendingAction action = new PendingAction(
                "pa_" + UUID.randomUUID().toString().replace("-", ""),
                userId,
                shopId,
                partySize,
                parsedArriveAt.format(ISO),
                normalizedRemark,
                LocalDateTime.now().format(ISO));

        try {
            redisTemplate.opsForValue().set(ACTION_KEY_PREFIX + action.id(), toJson(action), ACTION_TTL);
        } catch (RuntimeException exception) {
            log.error("写入预约确认请求失败: id={}", action.id(), exception);
            throw new BizException(ErrorCode.INTERNAL, "创建预约请求失败，请稍后重试");
        }
        return action;
    }

    /**
     * 读取确认请求：不存在、已过期、非本人一律 404。
     */
    public PendingAction get(Long userId, String id) {
        if (userId == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        if (!StringUtils.hasText(id)) {
            throw new BizException(ErrorCode.NOT_FOUND, MESSAGE_NOT_FOUND);
        }
        PendingAction action = readAction(id);
        if (action == null) {
            throw new BizException(ErrorCode.NOT_FOUND, MESSAGE_NOT_FOUND);
        }
        if (!userId.equals(action.userId())) {
            throw new BizException(ErrorCode.NOT_FOUND, MESSAGE_NOT_FOUND);
        }
        return action;
    }

    /**
     * 确认并落库，幂等：首次返回新 bookingId，重复确认返回同一 bookingId。
     *
     * @return 预约单 ID
     * @throws BizException 404 请求不存在/非本人/已过期；409 并发确认进行中；500 落库失败
     */
    public Long confirm(Long userId, String id) {
        PendingAction action = get(userId, id);
        String resultKey = RESULT_KEY_PREFIX + action.id();

        Long confirmedBookingId = readResult(resultKey);
        if (confirmedBookingId != null) {
            return confirmedBookingId;
        }

        Boolean acquired;
        try {
            acquired = redisTemplate.opsForValue()
                    .setIfAbsent(USED_KEY_PREFIX + action.id(), "1", USED_TTL);
        } catch (RuntimeException exception) {
            log.error("占用预约确认请求失败: id={}", action.id(), exception);
            throw new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
        }
        if (!Boolean.TRUE.equals(acquired)) {
            Long concurrentBookingId = readResult(resultKey);
            if (concurrentBookingId != null) {
                return concurrentBookingId;
            }
            throw new BizException(ErrorCode.CONFLICT, MESSAGE_CONFLICT);
        }

        ShopBooking booking = toBooking(action);
        try {
            bookingMapper.insert(booking);
        } catch (RuntimeException exception) {
            releaseUsedKey(action.id());
            log.error("写入预约单失败: actionId={}", action.id(), exception);
            throw new BizException(ErrorCode.INTERNAL, "预约创建失败，请稍后重试");
        }
        if (booking.getId() == null) {
            releaseUsedKey(action.id());
            log.error("预约单写入后未返回主键: actionId={}", action.id());
            throw new BizException(ErrorCode.INTERNAL, "预约创建失败，请稍后重试");
        }

        try {
            redisTemplate.opsForValue().set(resultKey, String.valueOf(booking.getId()), USED_TTL);
        } catch (RuntimeException exception) {
            // 落库已成功，不能因为结果回写失败让用户重试后变成“已使用”；记录后照常返回。
            log.warn("回写预约确认结果失败: actionId={}, bookingId={}", action.id(), booking.getId(), exception);
        }
        return booking.getId();
    }

    private ShopBooking toBooking(PendingAction action) {
        ShopBooking booking = new ShopBooking();
        booking.setShopId(action.shopId());
        booking.setUserId(action.userId());
        booking.setPartySize(action.partySize());
        booking.setArriveAt(LocalDateTime.parse(action.arriveAt(), ISO));
        booking.setRemark(action.remark());
        booking.setStatus("CREATED");
        return booking;
    }

    private PendingAction readAction(String id) {
        String json;
        try {
            json = redisTemplate.opsForValue().get(ACTION_KEY_PREFIX + id);
        } catch (RuntimeException exception) {
            log.error("读取预约确认请求失败: id={}", id, exception);
            throw new BizException(ErrorCode.INTERNAL, MESSAGE_UNAVAILABLE);
        }
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readValue(json, PendingAction.class);
        } catch (JsonProcessingException exception) {
            log.warn("预约确认请求反序列化失败: id={}", id, exception);
            return null;
        }
    }

    private Long readResult(String resultKey) {
        try {
            String value = redisTemplate.opsForValue().get(resultKey);
            if (!StringUtils.hasText(value)) {
                return null;
            }
            return Long.valueOf(value.trim());
        } catch (NumberFormatException exception) {
            log.warn("预约确认结果格式异常: key={}", resultKey, exception);
            return null;
        } catch (RuntimeException exception) {
            log.warn("读取预约确认结果失败: key={}", resultKey, exception);
            return null;
        }
    }

    private void releaseUsedKey(String actionId) {
        try {
            redisTemplate.delete(USED_KEY_PREFIX + actionId);
        } catch (RuntimeException exception) {
            log.warn("释放预约确认幂等键失败: actionId={}", actionId, exception);
        }
    }

    private static String toJson(PendingAction action) {
        try {
            return OBJECT_MAPPER.writeValueAsString(action);
        } catch (JsonProcessingException exception) {
            throw new BizException(ErrorCode.INTERNAL, "创建预约请求失败，请稍后重试");
        }
    }

    private static LocalDateTime parseArriveAt(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请提供到店时间");
        }
        for (DateTimeFormatter formatter : new DateTimeFormatter[]{ISO, SPACE_SECONDS, SPACE_MINUTES}) {
            try {
                return LocalDateTime.parse(text, formatter);
            } catch (DateTimeParseException ignored) {
                // 依次尝试下一种格式
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "到店时间格式不正确，请使用 yyyy-MM-dd HH:mm");
    }

    private static String normalizeRemark(String remark) {
        String trimmed = remark == null ? "" : remark.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_REMARK_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "备注最多 " + MAX_REMARK_LENGTH + " 字");
        }
        return trimmed;
    }
}
