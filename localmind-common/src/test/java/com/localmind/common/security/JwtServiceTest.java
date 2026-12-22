package com.localmind.common.security;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-COMMON-03 ~ TC-COMMON-06：JWT 签发/解析、过期、篡改与密钥强度。
 *
 * <p>纯单元测试，不启动 Spring，也不联网。
 */
class JwtServiceTest {

    /** 32 字节，正好满足 HS256 的最小密钥长度。 */
    private static final String SECRET_32_BYTES = "0123456789abcdef0123456789abcdef";

    private static final LoginUser USER = new LoginUser(7L, "13600000000", "MERCHANT", "测试用户");

    @Test
    void shouldCreateAndParseAccessTokenWithRole() {
        JwtService service = new JwtService(properties(Duration.ofHours(2)));

        String token = service.createAccessToken(USER);

        assertThat(token).isNotBlank();
        // 标准 JWT 由 header.payload.signature 三段组成
        assertThat(token.split("\\.")).hasSize(3);

        LoginUser parsed = service.parseAccess(token);
        assertThat(parsed).isEqualTo(USER);
        assertThat(parsed.id()).isEqualTo(7L);
        assertThat(parsed.role()).isEqualTo("MERCHANT");
        assertThat(parsed.phone()).isEqualTo("13600000000");
        assertThat(parsed.nickname()).isEqualTo("测试用户");
        assertThat(service.accessTtlSeconds()).isEqualTo(7200);
    }

    @Test
    void shouldRejectExpiredAccessTokenWithUnauthorized() throws Exception {
        // 1ms 有效期 + 睡眠 5ms：exp 以秒落库，parse 时必然已过期
        JwtService service = new JwtService(properties(Duration.ofMillis(1)));
        String token = service.createAccessToken(USER);

        Thread.sleep(5);

        assertThatThrownBy(() -> service.parseAccess(token))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
                    assertThat(ex.getMessage()).isEqualTo("登录已过期，请重新登录");
                });
    }

    @Test
    void shouldRejectTamperedTokenWithoutLeakingVerificationDetails() {
        JwtService service = new JwtService(properties(Duration.ofHours(2)));
        String token = service.createAccessToken(USER);

        // 改写 payload（role 由 MERCHANT 改成 ADMIN）但保留原签名：签名校验必须失败
        String[] parts = token.split("\\.");
        String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertThat(payloadJson).contains("\"role\":\"MERCHANT\"");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.replace("MERCHANT", "ADMIN").getBytes(StandardCharsets.UTF_8));
        String tampered = parts[0] + "." + forgedPayload + "." + parts[2];

        assertThatThrownBy(() -> service.parseAccess(tampered))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
                    // 统一文案：不把“签名不匹配/过期”等校验细节暴露给调用方
                    assertThat(ex.getMessage()).isEqualTo("登录已过期，请重新登录");
                    assertThat(ex.getMessage()).doesNotContain("JWT", "signature", "Signature", "MAC");
                });
    }

    @Test
    void shouldRejectSecretShorterThan32Bytes() {
        JwtProperties shortSecret = new JwtProperties();
        shortSecret.setSecret("0123456789abcdef0123456789abcde"); // 31 字节
        assertThatThrownBy(() -> new JwtService(shortSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");

        // null 等同于空密钥，同样必须快速失败，不能签发弱签名 token
        JwtProperties nullSecret = new JwtProperties();
        nullSecret.setSecret(null);
        assertThatThrownBy(() -> new JwtService(nullSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    private static JwtProperties properties(Duration accessTtl) {
        JwtProperties properties = new JwtProperties();
        properties.setSecret(SECRET_32_BYTES);
        properties.setAccessTtl(accessTtl);
        properties.setRefreshTtl(Duration.ofDays(7));
        properties.setIssuer("localmind-test");
        return properties;
    }
}
