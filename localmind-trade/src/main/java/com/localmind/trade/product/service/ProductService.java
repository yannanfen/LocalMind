package com.localmind.trade.product.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.product.dto.ProductRequest;
import com.localmind.trade.product.dto.ProductResponse;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.TradeStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductService {

    private final ProductMapper productMapper;
    private final ShopService shopService;

    public ProductService(ProductMapper productMapper, ShopService shopService) {
        this.productMapper = productMapper;
        this.shopService = shopService;
    }

    /** 公开：某店铺的在售商品。 */
    public PageResult<ProductResponse> pageByShop(Long shopId, long page, long size) {
        shopService.requireOpen(shopId);
        Page<Product> pager = new Page<>(page, Math.min(size, 100));
        productMapper.selectPage(pager, new LambdaQueryWrapper<Product>()
                .eq(Product::getShopId, shopId)
                .eq(Product::getStatus, TradeStatus.PRODUCT_ON_SHELF)
                .orderByDesc(Product::getId));
        return PageResult.of(pager, ProductResponse::from);
    }

    /** 公开：商品详情。 */
    public ProductResponse detail(Long productId) {
        Product product = productMapper.selectById(productId);
        if (product == null || !Integer.valueOf(TradeStatus.PRODUCT_ON_SHELF).equals(product.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "商品不存在或已下架");
        }
        return ProductResponse.from(product);
    }

    /** 商家：本店商品（含下架）。 */
    public PageResult<ProductResponse> merchantPage(Long userId, Long shopId, long page, long size) {
        shopService.requireOwned(userId, shopId);
        Page<Product> pager = new Page<>(page, Math.min(size, 100));
        productMapper.selectPage(pager, new LambdaQueryWrapper<Product>()
                .eq(Product::getShopId, shopId)
                .orderByDesc(Product::getId));
        return PageResult.of(pager, ProductResponse::from);
    }

    @Transactional
    public ProductResponse create(Long userId, Long shopId, ProductRequest request) {
        shopService.requireOwned(userId, shopId);
        Product product = new Product();
        product.setShopId(shopId);
        apply(product, request);
        product.setStatus(TradeStatus.PRODUCT_ON_SHELF);
        product.setVersion(0);
        productMapper.insert(product);
        return ProductResponse.from(product);
    }

    @Transactional
    public ProductResponse update(Long userId, Long productId, ProductRequest request) {
        Product product = require(productId);
        shopService.requireOwned(userId, product.getShopId());
        apply(product, request);
        int rows = productMapper.updateById(product);
        if (rows == 0) {
            throw new BizException(ErrorCode.CONFLICT, "商品已被修改，请刷新后重试");
        }
        return ProductResponse.from(product);
    }

    @Transactional
    public void changeStatus(Long userId, Long productId, boolean onShelf) {
        Product product = require(productId);
        shopService.requireOwned(userId, product.getShopId());
        product.setStatus(onShelf ? TradeStatus.PRODUCT_ON_SHELF : TradeStatus.PRODUCT_OFF_SHELF);
        productMapper.updateById(product);
    }

    public Product require(Long productId) {
        Product product = productMapper.selectById(productId);
        if (product == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        return product;
    }

    private void apply(Product product, ProductRequest request) {
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setStock(request.stock());
    }
}
