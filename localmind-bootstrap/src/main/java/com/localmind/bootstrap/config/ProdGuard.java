package com.localmind.bootstrap.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 生产环境启动自检（BS-11）。
 *
 * <p>只在 {@code prod} 档生效，容器启动完成后立刻校验两条硬约束：
 * 不允许灌种子数据、JWT secret 必须由环境注入且足够长。
 * 任一不满足直接抛异常，让 Spring 启动失败并以非 0 退出码结束进程，
 * 而不是带着开发密钥或测试账号对外提供服务。
 *
 * <p>与 {@code JwtService} 的 32 字节校验保持一致：那边防的是弱密钥，
 * 这里防的是“根本没配”和“配成了开发默认值”。
 */
@Component
@Profile("prod")
public class ProdGuard implements ApplicationRunner {

    /** JWT secret 最小字节数，与 JwtService 的校验阈值一致。 */
    static final int MIN_SECRET_BYTES = 32;

    private static final Logger log = LoggerFactory.getLogger(ProdGuard.class);

    private final boolean seedEnabled;
    private final String jwtSecret;

    public ProdGuard(@Value("${localmind.seed.enabled:true}") boolean seedEnabled,
                     @Value("${localmind.jwt.secret:}") String jwtSecret) {
        this.seedEnabled = seedEnabled;
        this.jwtSecret = jwtSecret;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (seedEnabled) {
            throw new IllegalStateException(
                    "生产环境禁止开启种子数据：请设置 localmind.seed.enabled=false");
        }
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "生产环境必须通过环境变量 JWT_SECRET 提供 localmind.jwt.secret");
        }
        int length = jwtSecret.getBytes(StandardCharsets.UTF_8).length;
        if (length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "生产环境 JWT secret 至少需要 " + MIN_SECRET_BYTES + " 字节，当前仅 " + length + " 字节");
        }
        log.info("生产环境启动自检通过：seed=false，JWT secret {} 字节", length);
    }
}
