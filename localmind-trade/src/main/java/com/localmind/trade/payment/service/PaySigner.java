package com.localmind.trade.payment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Mock 支付回调签名器（TR-28）。
 *
 * <p><b>算法</b>：{@code HMAC-SHA256(secret, orderNo + amount.toPlainString() + payNo + status)}，
 * 输出小写十六进制（64 个字符）。字段拼接无分隔符，依赖“订单号/流水号定长或不可含歧义字符”
 * 的既有约定；金额使用 {@link BigDecimal#toPlainString()}，避免科学计数法导致两端不一致。
 *
 * <p><b>密钥</b>：{@code localmind.pay.secret}，未配置时使用开发默认值，保证本地可自测。
 * 生产环境必须通过环境变量覆盖，且与调用方一致。
 */
@Component
public class PaySigner {

    private static final String ALGORITHM = "HmacSHA256";

    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secretBytes;

    public PaySigner(@Value("${localmind.pay.secret:localmind-dev-pay-secret}") String secret) {
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 计算签名。
     *
     * @param orderNo 业务订单号
     * @param amount  回调金额，按 {@link BigDecimal#toPlainString()} 参与签名
     * @param payNo   渠道支付流水号
     * @param status  支付状态
     * @return 小写十六进制 HMAC-SHA256（64 字符）
     * @throws IllegalArgumentException 任一字段为 null
     */
    public String sign(String orderNo, BigDecimal amount, String payNo, String status) {
        if (orderNo == null || amount == null || payNo == null || status == null) {
            throw new IllegalArgumentException("签名内容不能为空");
        }
        String content = orderNo + amount.toPlainString() + payNo + status;
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, ALGORITHM));
            return HEX.formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            // JDK 必定支持 HmacSHA256，这里属于不可恢复的运行时配置错误
            throw new IllegalStateException("HMAC-SHA256 签名失败", exception);
        }
    }

    /**
     * 校验签名；任一字段缺失或签名不匹配都返回 {@code false}，不抛异常，避免把“格式错误”
     * 与“系统故障”混为一谈。
     *
     * <p>比较前把调用方签名统一转小写，并用 {@link MessageDigest#isEqual(byte[], byte[])}
     * 做定长比较，避免逐字符短路带来的时序差异。
     */
    public boolean verify(String orderNo, BigDecimal amount, String payNo, String status, String sign) {
        if (orderNo == null || amount == null || payNo == null || status == null || sign == null) {
            return false;
        }
        String expected = sign(orderNo, amount, payNo, status);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = sign.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }
}
