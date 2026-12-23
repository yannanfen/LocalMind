package com.localmind.bootstrap.seed;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.ai.kb.service.KbDocumentService;
import com.localmind.trade.merchant.entity.Merchant;
import com.localmind.trade.merchant.mapper.MerchantMapper;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.entity.Shop;
import com.localmind.trade.shop.mapper.ShopMapper;
import com.localmind.trade.support.TradeStatus;
import com.localmind.trade.user.entity.User;
import com.localmind.trade.user.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;

/**
 * v1.3.0 演示数据丰富：内置的 4 家真实商家公开信息（14 个商品 + 24 篇知识库语料）幂等初始化。
 *
 * <p>运行条件与 {@link DataInitializer} 相同（{@code localmind.seed.enabled=true}），但两者互不依赖：
 * DataInitializer 只负责原有示例店与三个基础账号，本类在其之后运行（{@code @Order(100)}），
 * 以手机号/店铺名/商品名判重，可重复执行，也可在已有数据的库上单独补齐。
 *
 * <p>所有内容来自公开信息，价格均为参考价；来源与采集日期见 {@code docs/DATA_SOURCES.md}。
 * 新商家账号密码使用 {@code SEED_MERCHANT_PASSWORD} 加密存储，不落明文、不打印。
 */
@Component
@Order(100)
@ConditionalOnProperty(name = "localmind.seed.enabled", havingValue = "true", matchIfMissing = true)
public class DataEnrichmentInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataEnrichmentInitializer.class);

    private static final int DEMO_STOCK = 100;

    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final ShopMapper shopMapper;
    private final ProductMapper productMapper;
    private final PasswordEncoder passwordEncoder;
    private final DemoKbSeeder demoKbSeeder;
    private final String merchantPassword;

    public DataEnrichmentInitializer(UserMapper userMapper, MerchantMapper merchantMapper, ShopMapper shopMapper,
                                     ProductMapper productMapper, PasswordEncoder passwordEncoder,
                                     DemoKbSeeder demoKbSeeder,
                                     @Value("${localmind.seed.merchant-password:Merchant@123}") String merchantPassword) {
        this.userMapper = userMapper;
        this.merchantMapper = merchantMapper;
        this.shopMapper = shopMapper;
        this.productMapper = productMapper;
        this.passwordEncoder = passwordEncoder;
        this.demoKbSeeder = demoKbSeeder;
        this.merchantPassword = merchantPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        DemoDataCatalog.Catalog catalog;
        try {
            catalog = DemoDataCatalog.load();
        } catch (RuntimeException exception) {
            log.error("演示数据清单读取失败，跳过数据丰富：{}", exception.toString());
            return;
        }
        int shopsTouched = 0;
        int productsCreated = 0;
        int docsSeeded = 0;
        int docsExpected = 0;
        Long platformOwner = null;

        for (DemoDataCatalog.ShopSeed seed : catalog.shops()) {
            try {
                Shop shop = ensureShop(seed);
                if (shop == null) {
                    continue;
                }
                shopsTouched++;
                Long ownerId = ownerOf(shop);
                if (platformOwner == null && ownerId != null) {
                    platformOwner = ownerId;
                }
                if (ownerId != null) {
                    docsExpected += seed.docs().size();
                    docsSeeded += demoKbSeeder.seedDocuments(shop.getId(), ownerId, seed.docs());
                } else {
                    log.warn("店铺缺少可用的商家账号，跳过其知识库语料：shopId={}", shop.getId());
                }
                productsCreated += ensureProducts(shop.getId(), seed.products());
            } catch (Exception exception) {
                log.error("演示商家种子处理失败：key={}, name={}, error={}", seed.key(), seed.name(), exception.toString());
            }
        }

        if (platformOwner == null) {
            User admin = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getRole, TradeStatus.ROLE_ADMIN).last("LIMIT 1"));
            platformOwner = admin == null ? null : admin.getId();
        }
        docsExpected += catalog.platformDocs().size();
        if (platformOwner != null) {
            docsSeeded += demoKbSeeder.seedPlatformDocuments(platformOwner, catalog.platformDocs());
        } else {
            log.warn("未找到可用的文档归属账号，跳过平台通用知识库语料");
        }
        log.info("演示数据丰富完成：涉及店铺={}，新增商品={}，知识库 READY={}/{}（如需向量语义检索请配置真实 Embedding Key 后重建）",
                shopsTouched, productsCreated, docsSeeded, docsExpected);
    }

    /** 幂等准备商家账号、商家、店铺、商品；原有示例店只按名称定位。 */
    private Shop ensureShop(DemoDataCatalog.ShopSeed seed) {
        if (seed.existing() || seed.merchantPhone() == null || seed.merchantPhone().isBlank()) {
            Shop existingShop = shopMapper.selectOne(new LambdaQueryWrapper<Shop>()
                    .eq(Shop::getName, seed.existingShopName()).last("LIMIT 1"));
            if (existingShop == null) {
                log.warn("原有示例店铺不存在，跳过其知识库语料：{}", seed.existingShopName());
            }
            return existingShop;
        }

        User user = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getPhone, seed.merchantPhone()).last("LIMIT 1"));
        if (user == null) {
            user = new User();
            user.setPhone(seed.merchantPhone());
            user.setPasswordHash(passwordEncoder.encode(merchantPassword));
            user.setNickname(seed.merchantNickname());
            user.setRole(TradeStatus.ROLE_MERCHANT);
            user.setStatus(TradeStatus.USER_ENABLED);
            userMapper.insert(user);
            log.info("已创建演示商家账号：phone={}", seed.merchantPhone());
        }

        Merchant merchant = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, user.getId()).last("LIMIT 1"));
        if (merchant == null) {
            merchant = new Merchant();
            merchant.setUserId(user.getId());
            merchant.setName(seed.name());
            merchant.setLicenseNo(seed.licenseNo());
            merchant.setStatus(TradeStatus.MERCHANT_APPROVED);
            merchantMapper.insert(merchant);
        }

        Shop shop = shopMapper.selectOne(new LambdaQueryWrapper<Shop>()
                .eq(Shop::getName, seed.name()).last("LIMIT 1"));
        if (shop == null) {
            shop = new Shop();
            shop.setMerchantId(merchant.getId());
            shop.setName(seed.name());
            shop.setCategory(seed.category());
            shop.setAddress(seed.address());
            shop.setLat(seed.lat());
            shop.setLng(seed.lng());
            shop.setStatus(TradeStatus.SHOP_OPEN);
            applyPublicProfile(shop, seed);
            shopMapper.insert(shop);
        } else if (Objects.equals(shop.getMerchantId(), merchant.getId())) {
            boolean changed = applyPublicProfile(shop, seed);
            if (changed) {
                shopMapper.updateById(shop);
            }
        }
        return shop;
    }

    /** 写入 v1.3.0 新增的公开信息字段，返回是否有变化。 */
    private static boolean applyPublicProfile(Shop shop, DemoDataCatalog.ShopSeed seed) {
        boolean changed = false;
        changed |= setIfChanged(shop.getBusinessHours(), seed.businessHours(), shop::setBusinessHours);
        changed |= setIfChanged(shop.getAvgPrice(), seed.avgPrice(), shop::setAvgPrice);
        changed |= setIfChanged(shop.getSignatureDishes(), seed.signatureDishes(), shop::setSignatureDishes);
        changed |= setIfChanged(shop.getSourceUrl(), seed.sourceUrl(), shop::setSourceUrl);
        LocalDate collectedAt = parseDate(seed.sourceCollectedAt());
        if (collectedAt != null && !Objects.equals(shop.getSourceCollectedAt(), collectedAt)) {
            shop.setSourceCollectedAt(collectedAt);
            changed = true;
        }
        changed |= setIfChanged(shop.getCategory(), seed.category(), shop::setCategory);
        changed |= setIfChanged(shop.getAddress(), seed.address(), shop::setAddress);
        if (seed.lat() != null && !Objects.equals(shop.getLat(), seed.lat())) {
            shop.setLat(seed.lat());
            changed = true;
        }
        if (seed.lng() != null && !Objects.equals(shop.getLng(), seed.lng())) {
            shop.setLng(seed.lng());
            changed = true;
        }
        return changed;
    }

    private static boolean setIfChanged(String current, String next, java.util.function.Consumer<String> setter) {
        if (next != null && !next.isBlank() && !Objects.equals(current, next)) {
            setter.accept(next);
            return true;
        }
        return false;
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException exception) {
            return null;
        }
    }

    private Long ownerOf(Shop shop) {
        if (shop.getMerchantId() == null) {
            return null;
        }
        Merchant merchant = merchantMapper.selectById(shop.getMerchantId());
        return merchant == null ? null : merchant.getUserId();
    }

    /** 按 (shopId, name) 幂等补齐商品，返回新增数量。 */
    private int ensureProducts(Long shopId, List<DemoDataCatalog.ProductSeed> products) {
        int created = 0;
        for (DemoDataCatalog.ProductSeed seed : products) {
            Long count = productMapper.selectCount(new LambdaQueryWrapper<Product>()
                    .eq(Product::getShopId, shopId).eq(Product::getName, seed.name()));
            if (count != null && count > 0) {
                continue;
            }
            BigDecimal price = seed.price();
            if (price == null || price.signum() <= 0) {
                log.warn("跳过价格非法的演示商品：shopId={}, name={}", shopId, seed.name());
                continue;
            }
            Product product = new Product();
            product.setShopId(shopId);
            product.setName(seed.name());
            product.setDescription(seed.description());
            product.setPrice(price);
            product.setStock(seed.stock() == null ? DEMO_STOCK : seed.stock());
            product.setStatus(TradeStatus.PRODUCT_ON_SHELF);
            product.setVersion(0);
            productMapper.insert(product);
            created++;
        }
        return created;
    }
}
