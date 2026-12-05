package com.localmind.trade.payment;

import com.localmind.trade.payment.service.PaySigner;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TR-28：PaySigner 的 HMAC-SHA256 签名稳定性、验签与输出格式。
 */
class PaySignerTest {

    private static final String ORDER_NO = "LM20261205203000123456";
    private static final String PAY_NO = "PAY20261205203000001";
    private static final BigDecimal AMOUNT = new BigDecimal("59.90");

    private final PaySigner paySigner = new PaySigner("test-secret");

    @Test
    void signShouldBeStableForSameParameters() {
        String first = paySigner.sign(ORDER_NO, AMOUNT, PAY_NO, "SUCCESS");
        String second = paySigner.sign(ORDER_NO, AMOUNT, PAY_NO, "SUCCESS");

        assertThat(first).isEqualTo(second);
        assertThat(paySigner.verify(ORDER_NO, AMOUNT, PAY_NO, "SUCCESS", first)).isTrue();
    }

    @Test
    void verifyShouldRejectTamperedAmount() {
        String sign = paySigner.sign(ORDER_NO, AMOUNT, PAY_NO, "SUCCESS");

        assertThat(paySigner.verify(
                ORDER_NO, new BigDecimal("59.91"), PAY_NO, "SUCCESS", sign)).isFalse();
    }

    @Test
    void signShouldBeLowercaseHexWith64Characters() {
        String sign = paySigner.sign(ORDER_NO, AMOUNT, PAY_NO, "SUCCESS");

        assertThat(sign).hasSize(64);
        assertThat(sign).matches("[0-9a-f]{64}");
    }
}
