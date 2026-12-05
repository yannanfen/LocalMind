package com.localmind.trade.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponUseResult;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.entity.CouponTemplate;
import com.localmind.trade.coupon.entity.UserCoupon;
import com.localmind.trade.coupon.mapper.CouponTemplateMapper;
import com.localmind.trade.coupon.mapper.UserCouponMapper;
import com.localmind.trade.support.CouponStatus;
import com.localmind.trade.support.CouponType;
import com.localmind.trade.support.TradeStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户侧优惠券：领取、我的券、下单锁定核销、取消订单回退与过期批处理。
 *
 * <p>库存与一人一张都依赖数据库约束，不引入 Redis：{@code uk_user_template} 拦截重复领取，
 * {@code UPDATE ... WHERE remaining > 0} 拦截超发。
 *
 * <p>说明：{@link #bindOrder(Long, Long)} 不在《详细设计》§3.3 的类签名中，属于有意补充——
 * 订单插入后才能拿到 {@code order_id}，需要回填到 {@code user_coupon}，供取消订单时
 * {@code release(couponId, orderId)} 按订单精确匹配回退；否则同一张券出现过多次 {@code USED}
 * 时无法判断应回退哪一笔。
 */
@Service
public class CouponService {

    /** 实付金额下限：抵扣后至少还需支付 0.01 元，避免 0 元单。 */
    private static final BigDecimal MIN_PAY_AMOUNT = new BigDecimal("0.01");

    /** 过期任务单批上限：一条 SQL 最多处理 200 条，避免长事务与长时间持锁。 */
    private static final int MAX_EXPIRE_BATCH = 200;

    private final UserCouponMapper userCouponMapper;
    private final CouponTemplateMapper couponTemplateMapper;

    public CouponService(UserCouponMapper userCouponMapper,
                         CouponTemplateMapper couponTemplateMapper) {
        this.userCouponMapper = userCouponMapper;
        this.couponTemplateMapper = couponTemplateMapper;
    }

    /**
     * 领券：一人一张 + 不超发。
     *
     * <p>事务内先 INSERT 用户券（唯一索引拦截重复领取），再条件扣减模板库存；
     * 库存扣减失败抛 {@link ErrorCode#CONFLICT} 触发整体回滚，不会留下孤立的用户券。
     */
    @Transactional
    public UserCouponResponse receive(Long userId, Long templateId) {
        CouponTemplate template = couponTemplateMapper.selectById(templateId);
        LocalDateTime now = LocalDateTime.now();
        if (template == null
                || !Integer.valueOf(TradeStatus.COUPON_TEMPLATE_ENABLED).equals(template.getStatus())
                || template.getValidFrom() == null
                || template.getValidTo() == null
                || now.isBefore(template.getValidFrom())
                || now.isAfter(template.getValidTo())) {
            throw new BizException(ErrorCode.NOT_FOUND, "优惠券不存在或已失效");
        }

        UserCoupon coupon = new UserCoupon();
        coupon.setUserId(userId);
        coupon.setTemplateId(templateId);
        coupon.setStatus(CouponStatus.UNUSED);
        coupon.setReceivedAt(now);
        coupon.setExpireAt(template.getValidTo());
        try {
            userCouponMapper.insert(coupon);
        } catch (DuplicateKeyException exception) {
            // uk_user_template(user_id, template_id) 兜底一人一张
            throw new BizException(ErrorCode.CONFLICT, "您已领取过该券");
        }

        int updated = couponTemplateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .setSql("remaining = remaining - 1")
                .eq(CouponTemplate::getId, templateId)
                .gt(CouponTemplate::getRemaining, 0));
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "优惠券已领完");
        }
        return UserCouponResponse.from(coupon, template);
    }

    /**
     * 我的券：仅本人，status 可选（UNUSED/USED/EXPIRED），id 倒序，size 上限 100。
     *
     * <p>先分页查 {@code user_coupon}，再按模板 id 批量查 {@code coupon_template}，避免 N+1。
     */
    public PageResult<UserCouponResponse> mine(Long userId, String status, long page, long size) {
        Page<UserCoupon> pager = new Page<>(page, Math.min(Math.max(size, 1), 100));
        userCouponMapper.selectPage(pager, new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(status != null && !status.isBlank(), UserCoupon::getStatus, status)
                .orderByDesc(UserCoupon::getId));

        List<UserCoupon> coupons = pager.getRecords();
        if (coupons.isEmpty()) {
            return new PageResult<>(List.of(), pager.getTotal(), pager.getCurrent(), pager.getSize());
        }

        Set<Long> templateIds = coupons.stream()
                .map(UserCoupon::getTemplateId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, CouponTemplate> templates = templateIds.isEmpty()
                ? Map.of()
                : couponTemplateMapper.selectList(new LambdaQueryWrapper<CouponTemplate>()
                        .in(CouponTemplate::getId, templateIds))
                .stream()
                .collect(Collectors.toMap(CouponTemplate::getId, template -> template));

        List<UserCouponResponse> records = coupons.stream()
                .map(coupon -> UserCouponResponse.from(coupon, templates.get(coupon.getTemplateId())))
                .toList();
        return new PageResult<>(records, pager.getTotal(), pager.getCurrent(), pager.getSize());
    }

    /**
     * 下单锁定券：归属/状态/有效期/店铺/门槛全部校验通过后，条件更新为 {@code USED}。
     *
     * <p>条件更新（{@code status='UNUSED'}）保证并发下同一张券只会被一单核销，影响行数为 0
     * 说明状态已被其他请求改写。抵扣金额最终会再与订单金额做上限收敛，保证
     * {@code discount <= amount} 且 {@code amount - discount >= 0.01}。
     */
    @Transactional
    public CouponUseResult lockForUse(Long userId, Long couponId, Long shopId, BigDecimal amount) {
        if (amount == null || amount.compareTo(MIN_PAY_AMOUNT) < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单金额不能小于 0.01");
        }

        UserCoupon coupon = userCouponMapper.selectById(couponId);
        // 归属不符与不存在返回同一错误，避免探测他人券
        if (coupon == null || !Objects.equals(coupon.getUserId(), userId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "优惠券不存在");
        }
        if (!CouponStatus.UNUSED.equals(coupon.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "优惠券不可用");
        }
        LocalDateTime now = LocalDateTime.now();
        if (coupon.getExpireAt() == null || !coupon.getExpireAt().isAfter(now)) {
            throw new BizException(ErrorCode.CONFLICT, "优惠券已过期");
        }

        CouponTemplate template = couponTemplateMapper.selectById(coupon.getTemplateId());
        if (template == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "优惠券不存在");
        }
        if (!Objects.equals(template.getShopId(), shopId)) {
            throw new BizException(ErrorCode.CONFLICT, "该券不可用于当前店铺");
        }
        BigDecimal threshold = template.getThresholdAmount() == null
                ? BigDecimal.ZERO : template.getThresholdAmount();
        if (amount.compareTo(threshold) < 0) {
            throw new BizException(ErrorCode.CONFLICT, "订单金额未达到优惠券使用门槛");
        }

        BigDecimal discount = calculateDiscount(template, amount);

        int updated = userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getId, couponId)
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getStatus, CouponStatus.UNUSED)
                .set(UserCoupon::getStatus, CouponStatus.USED)
                .set(UserCoupon::getUsedAt, now));
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "优惠券状态已变更");
        }
        return new CouponUseResult(couponId, discount);
    }

    /**
     * 订单插入后回填 {@code user_coupon.order_id}，供 {@code release} 按订单匹配回退。
     *
     * <p>仅回填处于 {@code USED} 的券；券已被回退或参数缺失时静默跳过，不影响下单主流程。
     * 该方法是对《详细设计》§3.3 类签名的补充（原因见类注释）。
     */
    public void bindOrder(Long couponId, Long orderId) {
        if (couponId == null || orderId == null) {
            return;
        }
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getId, couponId)
                .eq(UserCoupon::getStatus, CouponStatus.USED)
                .set(UserCoupon::getOrderId, orderId));
    }

    /**
     * 取消订单回退券：仅当券为 {@code USED} 且 {@code order_id} 与参数一致时置回 {@code UNUSED}，
     * 同时清空 {@code order_id}、{@code used_at}。
     *
     * <p>幂等由 SQL 的 {@code WHERE status='USED' AND order_id=?} 保证：取消订单可能被重复调用
     * （用户重复点击、超时关单与手动取消并发），影响行数为 0 时静默返回，不抛异常。
     *
     * <p><b>有意不校验过期</b>：订单取消时即使券已过期也回到 {@code UNUSED}，再由过期任务
     * {@link #expireBatch(int)} 统一置为 {@code EXPIRED}。这偏离《详细设计》§3.3
     * “订单取消时 USED→UNUSED（仅当未过期）”，原因是取消订单不应因券已过期而失败；
     * 回退后的过期券在下次过期任务（每日 03:05）会被收口，不会重新被使用——
     * {@link #lockForUse(Long, Long, Long, BigDecimal)} 仍会校验有效期。
     */
    public void release(Long couponId, Long orderId) {
        userCouponMapper.releaseUsed(couponId, orderId);
    }

    /**
     * 过期任务单批处理：把已到期且仍为 {@code UNUSED} 的券置为 {@code EXPIRED}。
     *
     * <p>{@code limit} 收敛到 {@code [1, 200]}，防止调用方传入 0/负数导致空转或过大导致长事务；
     * 重复执行幂等（SQL 只命中 {@code UNUSED} 且 {@code expire_at < NOW()}）。
     *
     * @param limit 期望批量，超出范围时按边界值处理
     * @return 本次实际置为 {@code EXPIRED} 的行数，为 0 表示没有待过期券
     */
    public int expireBatch(int limit) {
        int bounded = Math.min(Math.max(limit, 1), MAX_EXPIRE_BATCH);
        return userCouponMapper.expireBatch(bounded);
    }

    /** 满减取券面额与订单金额较小者；折扣按 {@code amount * rate} 四舍五入到 2 位后求差额。 */
    private BigDecimal calculateDiscount(CouponTemplate template, BigDecimal amount) {
        BigDecimal discount;
        if (CouponType.FULL_REDUCTION.equals(template.getType())) {
            BigDecimal faceValue = template.getDiscountAmount() == null
                    ? BigDecimal.ZERO : template.getDiscountAmount();
            discount = faceValue.min(amount);
        } else if (CouponType.DISCOUNT.equals(template.getType())) {
            if (template.getDiscountRate() == null) {
                throw new BizException(ErrorCode.CONFLICT, "优惠券信息异常");
            }
            BigDecimal payAmount = amount.multiply(template.getDiscountRate())
                    .setScale(2, RoundingMode.HALF_UP);
            discount = amount.subtract(payAmount);
        } else {
            throw new BizException(ErrorCode.CONFLICT, "优惠券信息异常");
        }

        discount = discount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal maxDiscount = amount.setScale(2, RoundingMode.HALF_UP).subtract(MIN_PAY_AMOUNT);
        if (maxDiscount.signum() < 0) {
            maxDiscount = BigDecimal.ZERO;
        }
        return discount.compareTo(maxDiscount) > 0 ? maxDiscount : discount;
    }
}
