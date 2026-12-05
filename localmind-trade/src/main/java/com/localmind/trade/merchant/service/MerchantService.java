package com.localmind.trade.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.merchant.dto.MerchantApplyRequest;
import com.localmind.trade.merchant.dto.MerchantResponse;
import com.localmind.trade.merchant.entity.Merchant;
import com.localmind.trade.merchant.mapper.MerchantMapper;
import com.localmind.trade.support.TradeStatus;
import com.localmind.trade.user.entity.User;
import com.localmind.trade.user.mapper.UserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MerchantService {

    private final MerchantMapper merchantMapper;
    private final UserMapper userMapper;

    public MerchantService(MerchantMapper merchantMapper, UserMapper userMapper) {
        this.merchantMapper = merchantMapper;
        this.userMapper = userMapper;
    }

    @Transactional
    public MerchantResponse apply(Long userId, MerchantApplyRequest request) {
        Long exists = merchantMapper.selectCount(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.CONFLICT, "已提交过入驻申请，请等待审核");
        }
        Merchant merchant = new Merchant();
        merchant.setUserId(userId);
        merchant.setName(request.name());
        merchant.setLicenseNo(request.licenseNo());
        merchant.setStatus(TradeStatus.MERCHANT_PENDING);
        merchantMapper.insert(merchant);
        return MerchantResponse.from(merchant);
    }

    public Merchant requireByUserId(Long userId) {
        Merchant merchant = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId));
        if (merchant == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "尚未提交商家入驻申请");
        }
        return merchant;
    }

    public Merchant requireApproved(Long userId) {
        Merchant merchant = requireByUserId(userId);
        if (!Integer.valueOf(TradeStatus.MERCHANT_APPROVED).equals(merchant.getStatus())) {
            throw new BizException(ErrorCode.FORBIDDEN, "商家资质未通过审核");
        }
        return merchant;
    }

    public MerchantResponse profile(Long userId) {
        return MerchantResponse.from(requireByUserId(userId));
    }

    public PageResult<MerchantResponse> page(Integer status, long page, long size) {
        Page<Merchant> pager = new Page<>(page, Math.min(size, 100));
        merchantMapper.selectPage(pager, new LambdaQueryWrapper<Merchant>()
                .eq(status != null, Merchant::getStatus, status)
                .orderByDesc(Merchant::getId));
        return PageResult.of(pager, MerchantResponse::from);
    }

    @Transactional
    public void approve(Long merchantId) {
        Merchant merchant = requireById(merchantId);
        if (Integer.valueOf(TradeStatus.MERCHANT_APPROVED).equals(merchant.getStatus())) {
            return;
        }
        merchant.setStatus(TradeStatus.MERCHANT_APPROVED);
        merchant.setRejectReason(null);
        merchantMapper.updateById(merchant);
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, merchant.getUserId())
                .set(User::getRole, TradeStatus.ROLE_MERCHANT));
    }

    @Transactional
    public void reject(Long merchantId, String reason) {
        Merchant merchant = requireById(merchantId);
        if (Integer.valueOf(TradeStatus.MERCHANT_APPROVED).equals(merchant.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "已通过的商家不能驳回");
        }
        merchant.setStatus(TradeStatus.MERCHANT_REJECTED);
        merchant.setRejectReason(reason);
        merchantMapper.updateById(merchant);
    }

    public Merchant requireById(Long merchantId) {
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "商家不存在");
        }
        return merchant;
    }
}
