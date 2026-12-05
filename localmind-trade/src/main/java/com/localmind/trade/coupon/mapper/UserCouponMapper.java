package com.localmind.trade.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.trade.coupon.entity.UserCoupon;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserCouponMapper extends BaseMapper<UserCoupon> {

    /**
     * 取消订单回退券：仅当券仍为 {@code USED} 且 {@code order_id} 与参数一致时置回 {@code UNUSED}。
     *
     * <p>条件全部写在 UPDATE 的 WHERE 中，单语句原子完成；影响行数为 0 表示订单不匹配或券已被
     * 回退/改写，由调用方静默忽略（取消订单可能重复调用）。
     */
    @Update("UPDATE user_coupon SET status = 'UNUSED', order_id = NULL, used_at = NULL "
            + "WHERE id = #{couponId} AND status = 'USED' AND order_id = #{orderId}")
    int releaseUsed(@Param("couponId") Long couponId, @Param("orderId") Long orderId);

    /**
     * 批量把已到期且仍为 {@code UNUSED} 的券置为 {@code EXPIRED}，单次最多 {@code limit} 条。
     *
     * <p>{@code status = 'UNUSED'} 保证重复执行幂等；{@code expire_at < NOW()} 以数据库时钟为准。
     */
    @Update("UPDATE user_coupon SET status = 'EXPIRED', updated_at = NOW() "
            + "WHERE status = 'UNUSED' AND expire_at < NOW() LIMIT #{limit}")
    int expireBatch(@Param("limit") int limit);
}
