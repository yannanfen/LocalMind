package com.localmind.trade.seckill;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 秒杀 Lua 脚本的并发契约测试（对应 TC-SECKILL-03/04）。
 *
 * <p>不启动 Spring 上下文，直连本机 Redis；未启动 Redis 时自动跳过，CI 不会因此失败。
 * 手动运行：{@code mvn -pl localmind-trade test -Dtest=SeckillGrabLuaIT}。
 */
@Tag("integration")
class SeckillGrabConcurrencyTest {

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static RedisScript<Long> script;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        String body;
        try {
            body = new String(new ClassPathResource("lua/seckill_grab.lua").getInputStream().readAllBytes());
            redis.getConnectionFactory().getConnection().ping();
        } catch (Exception ex) {
            Assumptions.assumeTrue(false, "Redis 未启动，跳过秒杀 Lua 并发测试：" + ex.getMessage());
            return;
        }
        script = new DefaultRedisScript<>(body, Long.class);
    }

    @AfterAll
    static void close() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @Test
    void hundredThreadsGrabTenStock() throws Exception {
        String stockKey = "seckill:stock:9001";
        String usersKey = "seckill:users:9001";
        redis.delete(List.of(stockKey, usersKey));
        redis.opsForValue().set(stockKey, "10");

        int threads = 100;
        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            long userId = 1000 + i;
            pool.submit(() -> {
                try {
                    start.await();
                    Long r = redis.execute(script, List.of(stockKey, usersKey), String.valueOf(userId));
                    if (r != null && r == 1L) {
                        success.incrementAndGet();
                    } else if (r != null && r == -1L) {
                        soldOut.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await(30, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertEquals(10, success.get(), "库存 10 只能成功 10 次");
        assertEquals(90, soldOut.get(), "其余请求应返回售罄");
        assertEquals("0", redis.opsForValue().get(stockKey), "库存不允许为负");
        assertEquals(10L, redis.opsForSet().size(usersKey), "成功用户集合大小应为 10");
        redis.delete(List.of(stockKey, usersKey));
    }

    @Test
    void sameUserConcurrentGrabsOnlyOnce() throws Exception {
        String stockKey = "seckill:stock:9002";
        String usersKey = "seckill:users:9002";
        redis.delete(List.of(stockKey, usersKey));
        redis.opsForValue().set(stockKey, "5");

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    Long r = redis.execute(script, List.of(stockKey, usersKey), "7777");
                    if (r != null && r == 1L) {
                        success.incrementAndGet();
                    } else if (r != null && r == -2L) {
                        duplicate.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await(30, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertEquals(1, success.get(), "同一用户只能抢到一次");
        assertEquals(19, duplicate.get(), "其余请求应返回重复抢购");
        assertEquals("4", redis.opsForValue().get(stockKey), "只应扣减 1 件");
        redis.delete(List.of(stockKey, usersKey));
    }
}

