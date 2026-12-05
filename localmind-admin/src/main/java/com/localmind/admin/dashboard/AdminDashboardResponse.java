package com.localmind.admin.dashboard;

import java.math.BigDecimal;

/**
 * 运营看板指标（AD-03），口径均为“自然日”，时区固定 Asia/Shanghai。
 *
 * @param todayOrders       今日创建的订单数（全部状态）
 * @param todaySales        今日支付成功的销售额（status 为 PAID/COMPLETED 的实付金额之和）
 * @param newUsers          今日新增用户数
 * @param seckillSuccessRate 今日秒杀订单成功率（成功/尝试，取值 0~1，保留 4 位小数；无尝试时为 0）
 */
public record AdminDashboardResponse(
        long todayOrders,
        BigDecimal todaySales,
        long newUsers,
        BigDecimal seckillSuccessRate) {
}
