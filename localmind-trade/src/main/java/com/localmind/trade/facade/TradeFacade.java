package com.localmind.trade.facade;

import com.localmind.trade.coupon.dto.UserCouponResponse;

import java.util.List;

/**
 * 交易域对外门面（TR-45）：把订单、优惠券、推荐商品收敛成少量只读方法，供 AI 侧/其他模块调用。
 *
 * <p>所有方法只读，不修改交易状态；异常统一为
 * {@link com.localmind.common.exception.BizException}，调用方无需感知订单/优惠券模块的内部异常类型。
 */
public interface TradeFacade {

    /**
     * 查询订单摘要。
     *
     * @param userId  当前用户，用于归属校验
     * @param orderNo 业务订单号
     * @return 订单摘要
     * @throws com.localmind.common.exception.BizException {@code NOT_FOUND} 订单不存在或不属于该用户；
     *                                                     {@code INTERNAL} 未预期异常
     */
    OrderBrief queryOrder(Long userId, String orderNo);

    /**
     * 查询用户优惠券列表，按领取时间倒序。
     *
     * @param userId 当前用户
     * @param status 券状态过滤（UNUSED/USED/EXPIRED），为 {@code null} 时返回全部
     * @return 优惠券列表
     * @throws com.localmind.common.exception.BizException {@code INTERNAL} 未预期异常
     */
    List<UserCouponResponse> listCoupons(Long userId, String status);

    /**
     * 推荐店铺在售商品：按商品 id 倒序取前 {@code limit} 个。
     *
     * @param shopId 店铺 ID
     * @param limit  期望数量，收敛到 {@code [1, 20]}
     * @return 商品摘要列表，无在售商品时为空列表
     * @throws com.localmind.common.exception.BizException {@code INTERNAL} 未预期异常
     */
    List<ProductBrief> recommend(Long shopId, int limit);
}
