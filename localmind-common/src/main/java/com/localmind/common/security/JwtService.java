package com.localmind.common.security;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * JWT 签发与校验。Access/Refresh 用 {@code typ} 声明区分，避免刷新令牌被当作访问令牌使用。
 */
@Component
public class JwtService {

    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_PHONE = "phone";
    private static final String CLAIM_NICKNAME = "nickname";
    private static final String CLAIM_TYPE = "typ";
    private static final String TYPE_ACCESS = "access";
    private static final String TYPE_REFRESH = "refresh";

    private final SecretKey key;
    private final JwtProperties properties;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        String secret = properties.getSecret();
        byte[] bytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("localmind.jwt.secret 至少需要 32 字节，请通过 JWT_SECRET 配置");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
    }

    public String createAccessToken(LoginUser user) {
        return create(user, TYPE_ACCESS, properties.getAccessTtl());
    }

    public String createRefreshToken(LoginUser user) {
        return create(user, TYPE_REFRESH, properties.getRefreshTtl());
    }

    public LoginUser parseAccess(String token) {
        return parse(token, TYPE_ACCESS);
    }

    public LoginUser parseRefresh(String token) {
        return parse(token, TYPE_REFRESH);
    }

    public long accessTtlSeconds() {
        return properties.getAccessTtl().toSeconds();
    }

    private String create(LoginUser user, String type, Duration ttl) {
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(properties.getIssuer())
                .subject(String.valueOf(user.id()))
                .claim(CLAIM_ROLE, user.role())
                .claim(CLAIM_PHONE, user.phone())
                .claim(CLAIM_NICKNAME, user.nickname())
                .claim(CLAIM_TYPE, type)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key)
                .compact();
    }

    private LoginUser parse(String token, String expectedType) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            if (!expectedType.equals(claims.get(CLAIM_TYPE, String.class))) {
                throw new BizException(ErrorCode.UNAUTHORIZED, "token 类型不正确");
            }
            return new LoginUser(
                    Long.valueOf(claims.getSubject()),
                    claims.get(CLAIM_PHONE, String.class),
                    claims.get(CLAIM_ROLE, String.class),
                    claims.get(CLAIM_NICKNAME, String.class));
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "登录已过期，请重新登录");
        }
    }
}
