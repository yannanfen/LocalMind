package com.localmind.bootstrap.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProdGuard} 的启动自检规则（BS-11）。
 *
 * <p>直接 new 出被测对象，不启动 Spring 上下文：
 * {@code @Profile} 是否生效属于容器行为，这里只覆盖“校验规则本身”。
 */
class ProdGuardTest {

    /** 32 字节，刚好达到下限。 */
    private static final String OK_SECRET = "0123456789abcdef0123456789abcdef";

    private static final DefaultApplicationArguments NO_ARGS = new DefaultApplicationArguments(new String[0]);

    @Test
    void acceptsSeedDisabledAndStrongSecret() {
        ProdGuard guard = new ProdGuard(false, OK_SECRET);

        assertDoesNotThrow(() -> guard.run(NO_ARGS));
    }

    @Test
    void rejectsSeedDataInProd() {
        ProdGuard guard = new ProdGuard(true, OK_SECRET);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> guard.run(NO_ARGS));
        assertTrue(ex.getMessage().contains("种子数据"), "错误信息应提示关闭 seed: " + ex.getMessage());
    }

    @Test
    void rejectsBlankSecret() {
        ProdGuard guard = new ProdGuard(false, "  ");

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> guard.run(NO_ARGS));
        assertTrue(ex.getMessage().contains("JWT_SECRET"), "错误信息应提示 JWT_SECRET: " + ex.getMessage());
    }

    @Test
    void rejectsMissingSecret() {
        ProdGuard guard = new ProdGuard(false, null);

        assertThrows(IllegalStateException.class, () -> guard.run(NO_ARGS));
    }

    @Test
    void rejectsShortSecret() {
        ProdGuard guard = new ProdGuard(false, "too-short-secret");

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> guard.run(NO_ARGS));
        assertTrue(ex.getMessage().contains("32"), "错误信息应提示最小长度: " + ex.getMessage());
    }
}
