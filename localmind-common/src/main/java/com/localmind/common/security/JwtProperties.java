package com.localmind.common.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * JWT 配置。密钥从环境变量注入；类里不再保留任何默认密钥，
 * 开发密钥只放在 {@code application-dev.yml}，避免非 dev 环境静默用上弱密钥。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "localmind.jwt")
public class JwtProperties {

    /**
     * HS256 密钥，至少 32 字节。无默认值：
     * dev 档由 application-dev.yml 提供，生产环境必须通过 JWT_SECRET 注入。
     */
    private String secret;

    /** Access Token 有效期，默认 2 小时。 */
    private Duration accessTtl = Duration.ofHours(2);

    /** Refresh Token 有效期，默认 7 天。 */
    private Duration refreshTtl = Duration.ofDays(7);

    /** 签发者。 */
    private String issuer = "localmind";
}
