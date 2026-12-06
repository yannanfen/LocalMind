package com.localmind.ai.budget;

import com.localmind.ai.chat.mapper.AiUsageMapper;
import com.localmind.ai.chat.usage.TokenUsage;
import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * AI token 预算守卫（VR-03）。
 *
 * <p>预算口径是 DeepSeek API 返回的真实 prompt+completion token，而不是字符数。
 * 累计值优先读 Redis {@value #BUDGET_KEY}，Redis 缺失或不可用时回退到
 * {@code ai_usage} 全表汇总，保证多实例部署下仍有一个共享的快速计数。
 *
 * <p>达到 {@code warn} 阈值时只记 WARN，不阻断；达到 {@code limit} 时抛
 * {@link ErrorCode#TOO_MANY_REQUESTS}，由调用方在真正发起 LLM 请求前拦截。
 * 拒答等不调用模型的路径不经过本服务，因此不会被预算拦截，也不会扣 token。
 */
@Service
public class AiBudgetService {

    /** Redis 累计用量 key，全实例共享。 */
    public static final String BUDGET_KEY = "ai:budget:total";

    /** 配置缺失时的硬上限。 */
    static final long DEFAULT_LIMIT = 900_000L;

    /** 配置缺失时的告警阈值。 */
    static final long DEFAULT_WARN = 800_000L;

    /** 配置缺失时的 Redis 过期时间。 */
    static final Duration DEFAULT_TTL = Duration.ofDays(1);

    private static final Logger log = LoggerFactory.getLogger(AiBudgetService.class);

    private final StringRedisTemplate redisTemplate;
    private final AiUsageMapper usageMapper;
    private final long limit;
    private final long warn;
    private final Duration ttl;

    /**
     * @param redisTemplate Redis 客户端，用于快速累计与多实例共享
     * @param usageMapper   用量流水 Mapper，用于 Redis 缺失时回源
     * @param properties    AI 配置，读取 {@code localmind.ai.budget}
     */
    public AiBudgetService(StringRedisTemplate redisTemplate, AiUsageMapper usageMapper,
                           AiProperties properties) {
        this.redisTemplate = redisTemplate;
        this.usageMapper = usageMapper;
        AiProperties.Budget budget = properties == null ? null : properties.getBudget();
        this.limit = budget == null ? DEFAULT_LIMIT : budget.getLimit();
        this.warn = budget == null ? DEFAULT_WARN : budget.getWarn();
        this.ttl = budget == null || budget.getTtl() == null ? DEFAULT_TTL : budget.getTtl();
    }

    /**
     * 当前累计 token：Redis 优先，缺失或异常时回退数据库，并尽量把结果回种 Redis。
     *
     * @return 非负累计 token 数
     */
    public long currentTotalTokens() {
        Long cached = readRedisTotal();
        if (cached != null) {
            return cached;
        }
        long total = readDatabaseTotal();
        seedRedis(total);
        return total;
    }

    /**
     * 模型调用前的预算检查。
     *
     * @throws BizException 累计用量达到 {@code limit} 时抛出 429
     */
    public void ensureBudget() {
        long total = currentTotalTokens();
        if (total >= limit) {
            log.warn("AI 预算已用尽，拒绝新的模型调用: used={}, limit={}", total, limit);
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "AI 预算已用尽，请稍后再试");
        }
        if (total >= warn) {
            // 每次调用都提醒，避免告警只出现一次后被忽略。
            log.warn("AI 预算达到告警阈值: used={}, warn={}, limit={}", total, warn, limit);
        }
    }

    /**
     * 将一次调用的真实/估算 token 累加进 Redis。
     *
     * <p>Redis 失败只记 WARN 并忽略：用量已经落库，下一次读不到缓存时会回源数据库，
     * 不能因为缓存故障让对话整体失败。key 未设置 TTL 时补上配置的过期时间。
     *
     * @param usage 本次 token 用量，可为 {@code null}
     */
    public void addTokens(TokenUsage usage) {
        if (usage == null || usage.totalTokens() <= 0) {
            return;
        }
        try {
            redisTemplate.opsForValue().increment(BUDGET_KEY, usage.totalTokens());
            Long expire = redisTemplate.getExpire(BUDGET_KEY);
            if (expire == null || expire < 0) {
                redisTemplate.expire(BUDGET_KEY, ttl);
            }
        } catch (RuntimeException e) {
            log.warn("AI 预算 Redis 回写失败，已忽略: {}", e.getMessage());
        }
    }

    /**
     * 读取 Redis 累计值；不存在、非法或 Redis 异常统一返回 {@code null}。
     */
    private Long readRedisTotal() {
        try {
            String raw = redisTemplate.opsForValue().get(BUDGET_KEY);
            if (!StringUtils.hasText(raw)) {
                return null;
            }
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (RuntimeException e) {
            log.warn("读取 AI 预算缓存失败，回退数据库统计: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 回源 {@code ai_usage} 全表汇总。
     */
    private long readDatabaseTotal() {
        Long total = usageMapper == null ? null : usageMapper.sumTotalTokens();
        return total == null ? 0L : Math.max(0L, total);
    }

    /**
     * 把数据库汇总值写回 Redis；失败不影响本次判断。
     */
    private void seedRedis(long total) {
        try {
            redisTemplate.opsForValue().set(BUDGET_KEY, String.valueOf(total), ttl);
        } catch (RuntimeException e) {
            log.warn("回种 AI 预算缓存失败，已忽略: {}", e.getMessage());
        }
    }
}
