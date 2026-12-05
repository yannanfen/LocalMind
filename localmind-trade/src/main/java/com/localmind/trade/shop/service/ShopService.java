package com.localmind.trade.shop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.merchant.entity.Merchant;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.shop.dto.ShopRequest;
import com.localmind.trade.shop.dto.ShopResponse;
import com.localmind.trade.shop.entity.Shop;
import com.localmind.trade.shop.mapper.ShopMapper;
import com.localmind.trade.support.TradeStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
public class ShopService {

    private final ShopMapper shopMapper;
    private final MerchantService merchantService;

    public ShopService(ShopMapper shopMapper, MerchantService merchantService) {
        this.shopMapper = shopMapper;
        this.merchantService = merchantService;
    }

    public PageResult<ShopResponse> page(String category, long page, long size) {
        Page<Shop> pager = new Page<>(page, Math.min(size, 100));
        shopMapper.selectPage(pager, new LambdaQueryWrapper<Shop>()
                .eq(Shop::getStatus, TradeStatus.SHOP_OPEN)
                .eq(StringUtils.hasText(category), Shop::getCategory, category)
                .orderByDesc(Shop::getId));
        return PageResult.of(pager, ShopResponse::from);
    }

    public ShopResponse detail(Long shopId) {
        return ShopResponse.from(requireOpen(shopId));
    }

    public List<ShopResponse> mine(Long userId) {
        Merchant merchant = merchantService.requireByUserId(userId);
        return shopMapper.selectList(new LambdaQueryWrapper<Shop>()
                        .eq(Shop::getMerchantId, merchant.getId())
                        .orderByDesc(Shop::getId))
                .stream().map(ShopResponse::from).toList();
    }

    @Transactional
    public ShopResponse create(Long userId, ShopRequest request) {
        Merchant merchant = merchantService.requireApproved(userId);
        Shop shop = new Shop();
        shop.setMerchantId(merchant.getId());
        apply(shop, request);
        shop.setStatus(TradeStatus.SHOP_OPEN);
        shopMapper.insert(shop);
        return ShopResponse.from(shop);
    }

    @Transactional
    public ShopResponse update(Long userId, Long shopId, ShopRequest request) {
        Shop shop = requireOwned(userId, shopId);
        apply(shop, request);
        shopMapper.updateById(shop);
        return ShopResponse.from(shop);
    }

    @Transactional
    public void changeStatus(Long userId, Long shopId, boolean open) {
        Shop shop = requireOwned(userId, shopId);
        shop.setStatus(open ? TradeStatus.SHOP_OPEN : TradeStatus.SHOP_CLOSED);
        shopMapper.updateById(shop);
    }

    public Shop requireOwned(Long userId, Long shopId) {
        Merchant merchant = merchantService.requireByUserId(userId);
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        if (!merchant.getId().equals(shop.getMerchantId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该店铺");
        }
        return shop;
    }

    public Shop requireOpen(Long shopId) {
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null || !Integer.valueOf(TradeStatus.SHOP_OPEN).equals(shop.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "店铺不存在或已歇业");
        }
        return shop;
    }

    private void apply(Shop shop, ShopRequest request) {
        shop.setName(request.name());
        shop.setCategory(request.category());
        shop.setAddress(request.address());
        shop.setLat(request.lat());
        shop.setLng(request.lng());
    }
}
