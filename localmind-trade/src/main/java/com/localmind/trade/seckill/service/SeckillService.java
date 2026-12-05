package com.localmind.trade.seckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.seckill.dto.SeckillActivityRequest;
import com.localmind.trade.seckill.dto.SeckillActivityResponse;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.TradeStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 秒杀活动管理：商家创建、公开列表与详情。
 *
 * <p>抢购链路（Lua 扣减、Kafka 落单）由 TR-34 起的任务实现，本类只负责活动与规则校验。
 */
@Service
public class SeckillService {

    private final SeckillActivityMapper seckillActivityMapper;
    private final ProductMapper productMapper;
    private final MerchantService merchantService;
    private final ShopService shopService;

    public SeckillService(SeckillActivityMapper seckillActivityMapper,
                         ProductMapper productMapper,
                         MerchantService merchantService,
                         ShopService shopService) {
        this.seckillActivityMapper = seckillActivityMapper;
        this.productMapper = productMapper;
        this.merchantService = merchantService;
        this.shopService = shopService;
    }

    /**
     * 商家创建秒杀活动：商品必须属于本店且在售，秒杀价必须低于原价，结束时间晚于开始时间。
     */
    @Transactional
    public SeckillActivityResponse create(Long merchantUserId, Long shopId,
                                          SeckillActivityRequest request) {
        merchantService.requireApproved(merchantUserId);
        shopService.requireOwned(merchantUserId, shopId);

        Product product = productMapper.selectById(request.productId());
        if (product == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        if (!shopId.equals(product.getShopId())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "商品不属于该店铺");
        }
        if (!Integer.valueOf(TradeStatus.PRODUCT_ON_SHELF).equals(product.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "商品已下架，不能创建秒杀活动");
        }
        if (!request.endAt().isAfter(request.startAt())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "结束时间必须晚于开始时间");
        }
        if (request.seckillPrice().compareTo(product.getPrice()) >= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "秒杀价必须低于商品原价");
        }

        SeckillActivity activity = new SeckillActivity();
        activity.setShopId(shopId);
        activity.setProductId(product.getId());
        activity.setSeckillPrice(request.seckillPrice());
        activity.setStock(request.stock());
        activity.setStartAt(request.startAt());
        activity.setEndAt(request.endAt());
        activity.setStatus(SeckillStatus.ONLINE);
        seckillActivityMapper.insert(activity);
        return SeckillActivityResponse.from(activity, product.getName());
    }

    /**
     * 公开列表：只返回已上线且尚未结束的活动，按开始时间升序。
     *
     * @param shopId 可选的店铺过滤条件，为空时返回全平台活动
     */
    public PageResult<SeckillActivityResponse> pageByShop(Long shopId, int page, int size) {
        Page<SeckillActivity> pager = new Page<>(page, Math.min(size, 100));
        seckillActivityMapper.selectPage(pager, new LambdaQueryWrapper<SeckillActivity>()
                .eq(shopId != null, SeckillActivity::getShopId, shopId)
                .eq(SeckillActivity::getStatus, SeckillStatus.ONLINE)
                .gt(SeckillActivity::getEndAt, LocalDateTime.now())
                .orderByAsc(SeckillActivity::getStartAt)
                .orderByAsc(SeckillActivity::getId));
        Map<Long, String> productNames = productNames(pager.getRecords());
        return PageResult.of(pager,
                activity -> SeckillActivityResponse.from(activity,
                        productNames.get(activity.getProductId())));
    }

    public SeckillActivityResponse detail(Long activityId) {
        SeckillActivity activity = seckillActivityMapper.selectById(activityId);
        if (activity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "活动不存在");
        }
        Product product = productMapper.selectById(activity.getProductId());
        return SeckillActivityResponse.from(activity, product == null ? null : product.getName());
    }

    /** 批量回填商品名，避免列表逐条查商品。 */
    private Map<Long, String> productNames(List<SeckillActivity> activities) {
        List<Long> productIds = activities.stream()
                .map(SeckillActivity::getProductId)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Product::getName,
                        (left, right) -> left));
    }

    /** 供后续任务复用：取活动实体，不存在即 404。 */
    public SeckillActivity require(Long activityId) {
        SeckillActivity activity = seckillActivityMapper.selectById(activityId);
        if (activity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "活动不存在");
        }
        return activity;
    }
}
