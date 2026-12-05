package com.localmind.trade.cache;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 多级缓存配置（TR-39）。
 *
 * <p>默认值即生产可用的保守值：本地最多 1 万条、本地写入后 5 分钟过期、Redis 默认 30 分钟、
 * 空值缓存 60 秒，避免一次穿透把不存在的商品/店铺反复打到 DB。
 *
 * <p>本类用 {@code @Component} 注册，交给 Spring Boot 的
 * {@code ConfigurationPropertiesBindingPostProcessor} 绑定；如果团队改用
 * {@code @EnableConfigurationProperties(CacheProperties.class)} 统一注册，需要同时移除
 * {@code @Component}，否则会出现两个同类型 Bean。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "localmind.cache")
public class CacheProperties {

    /** 总开关；关闭后 {@link MultiLevelCache} 直接回源，不读也不写任何缓存层。 */
    private boolean enabled = true;

    /** 本地 Caffeine 最大条目数。 */
    private long localMaxSize = 10_000L;

    /** 本地 Caffeine 写入后过期时间，控制单机内存占用。 */
    private Duration localTtl = Duration.ofMinutes(5);

    /** 调用方未显式指定 TTL 时使用的默认逻辑/物理过期时间。 */
    private Duration redisTtl = Duration.ofMinutes(30);

    /** 空值缓存的逻辑与物理过期时间，需明显短于正常值，避免误伤新增数据。 */
    private Duration nullTtl = Duration.ofSeconds(60);

    /** Redis key 前缀，与其它业务 key 隔离。 */
    private String keyPrefix = "lm:cache:";
}
