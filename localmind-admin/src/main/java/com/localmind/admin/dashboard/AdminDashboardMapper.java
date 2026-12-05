package com.localmind.admin.dashboard;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 看板所需的只读聚合查询（AD-03）。
 *
 * <p>全部是纯 SELECT：不改表结构、不动 trade 的业务逻辑。
 * 时间区间统一为左闭右开 {@code [start, end)}，由 Service 按自然日算好再传入，
 * 避免 SQL 里出现 {@code DATE(created_at) = ?} 这类无法走索引的写法。
 */
@Mapper
public interface AdminDashboardMapper {

    /** 区间内创建的订单数（含已取消，用于看“今日单量”）。 */
    @Select("""
            SELECT COUNT(*)
            FROM orders
            WHERE created_at >= #{start} AND created_at < #{end}
            """)
    long countOrders(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 区间内支付成功的实付金额合计；无记录时 COALESCE 保证返回 0 而非 null。 */
    @Select("""
            SELECT COALESCE(SUM(pay_amount), 0)
            FROM orders
            WHERE status IN ('PAID', 'COMPLETED')
              AND paid_at >= #{start} AND paid_at < #{end}
            """)
    BigDecimal sumPaidAmount(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 区间内新增用户数。 */
    @Select("""
            SELECT COUNT(*)
            FROM `user`
            WHERE created_at >= #{start} AND created_at < #{end}
            """)
    long countNewUsers(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 区间内的秒杀“尝试”数：每条 seckill_order 记录即一次抢购尝试。 */
    @Select("""
            SELECT COUNT(*)
            FROM seckill_order
            WHERE created_at >= #{start} AND created_at < #{end}
            """)
    long countSeckillAttempts(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 区间内的秒杀“成功”数：占住名额的有效单（CREATED/PAID），不含 CANCELLED/FAILED。 */
    @Select("""
            SELECT COUNT(*)
            FROM seckill_order
            WHERE status IN ('CREATED', 'PAID')
              AND created_at >= #{start} AND created_at < #{end}
            """)
    long countSeckillSuccess(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
