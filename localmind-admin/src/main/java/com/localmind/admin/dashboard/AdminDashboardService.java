package com.localmind.admin.dashboard;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 运营看板聚合（AD-03）。
 *
 * <p>“今日”固定按 {@code Asia/Shanghai} 的自然日计算，避免服务器跑在 UTC 时统计口径漂移；
 * 时间窗统一左闭右开 {@code [今天 00:00, 明天 00:00)}。
 */
@Service
public class AdminDashboardService {

    /** 看板口径时区：与业务方（厦门）一致。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 成功率保留 4 位小数，够前端展示又不会引入浮点误差。 */
    private static final int RATE_SCALE = 4;

    private final AdminDashboardMapper adminDashboardMapper;

    public AdminDashboardService(AdminDashboardMapper adminDashboardMapper) {
        this.adminDashboardMapper = adminDashboardMapper;
    }

    /** 取今日看板指标。 */
    public AdminDashboardResponse today() {
        LocalDate day = LocalDate.now(ZONE);
        LocalDateTime start = day.atStartOfDay();
        LocalDateTime end = start.plusDays(1L);

        BigDecimal sales = adminDashboardMapper.sumPaidAmount(start, end);
        long attempts = adminDashboardMapper.countSeckillAttempts(start, end);
        long success = adminDashboardMapper.countSeckillSuccess(start, end);

        return new AdminDashboardResponse(
                adminDashboardMapper.countOrders(start, end),
                sales == null ? BigDecimal.ZERO : sales,
                adminDashboardMapper.countNewUsers(start, end),
                successRate(success, attempts));
    }

    /** 成功率 = 成功 / 尝试；没有尝试时按 0 处理，避免除零。 */
    private static BigDecimal successRate(long success, long attempts) {
        if (attempts <= 0L) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(success).divide(BigDecimal.valueOf(attempts), RATE_SCALE, RoundingMode.HALF_UP);
    }
}
