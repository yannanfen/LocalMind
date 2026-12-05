package com.localmind.common.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * JWT 配置。密钥从环境变量注入，仓库内只保留开发用默认值。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "localmind.jwt")
public class JwtProperties {

    /** HS256 密钥，至少 32 字节。生产环境必须通过 JWT_SECRET 注入。 */
    private String secret = "localmind-dev-secret-change-me-in-production-0123456789";

    /** Access Token 有效期，默认 2 小时。 */
    private Duration accessTtl = Duration.ofHours(2);

    /** Refresh Token 有效期，默认 7 天。 */
    private Duration refreshTtl = Duration.ofDays(7);

    /** 签发者。 */
    private String issuer = "localmind";
}
