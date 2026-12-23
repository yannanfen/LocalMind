package com.localmind.bootstrap.seed;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 本地开发种子数据，幂等：只检测 admin 手机号是否存在。
 * 生产环境请设置 localmind.seed.enabled=false。
 * 管理员初始手机号与密码由部署者通过 SEED_ADMIN_PHONE / SEED_ADMIN_PASSWORD 注入，没有默认值。
 * 商家/用户种子密码可用 SEED_MERCHANT_PASSWORD / SEED_USER_PASSWORD 覆盖。
 */
@Component
@Order(0)
@ConditionalOnProperty(name = "localmind.seed.enabled", havingValue = "true", matchIfMissing = true)
public class DataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private static final String MERCHANT_PHONE = "13900000001";
    private static final String USER_PHONE = "13700000001";

    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final ShopMapper shopMapper;
    private final ProductMapper productMapper;
    private final PasswordEncoder passwordEncoder;
    private final String adminPhone;
    private final String adminPassword;
    private final String merchantPassword;
    private final String userPassword;

    public DataInitializer(UserMapper userMapper, MerchantMapper merchantMapper, ShopMapper shopMapper,
                           ProductMapper productMapper, PasswordEncoder passwordEncoder,
                           @Value("${localmind.seed.admin-phone:}") String adminPhone,
                           @Value("${localmind.seed.admin-password:}") String adminPassword,
                           @Value("${localmind.seed.merchant-password:Merchant@123}") String merchantPassword,
                           @Value("${localmind.seed.user-password:User@12345}") String userPassword) {
        this.userMapper = userMapper;
        this.merchantMapper = merchantMapper;
        this.shopMapper = shopMapper;
        this.productMapper = productMapper;
        this.passwordEncoder = passwordEncoder;
        this.adminPhone = adminPhone;
        this.adminPassword = adminPassword;
        this.merchantPassword = merchantPassword;
        this.userPassword = userPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        requireAdminConfig();
        if (userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getPhone, adminPhone)) > 0) {
            log.info("种子数据已存在，跳过初始化");
            return;
        }

        seedUser(adminPhone, adminPassword, "平台管理员", TradeStatus.ROLE_ADMIN);
        User merchantUser = seedUser(MERCHANT_PHONE, merchantPassword, "阿香米线店长", TradeStatus.ROLE_MERCHANT);
        seedUser(USER_PHONE, userPassword, "测试用户", TradeStatus.ROLE_USER);

        Merchant merchant = new Merchant();
        merchant.setUserId(merchantUser.getId());
        merchant.setName("阿香米线（厦门软件园店）");
        merchant.setLicenseNo("91350200MA00000001");
        merchant.setStatus(TradeStatus.MERCHANT_APPROVED);
        merchantMapper.insert(merchant);

        Shop shop = new Shop();
        shop.setMerchantId(merchant.getId());
        shop.setName("阿香米线（厦门软件园店）");
        shop.setCategory("快餐简餐");
        shop.setAddress("厦门市集美区软件园三期 B 区 12 号");
        shop.setLat(new BigDecimal("24.612300"));
        shop.setLng(new BigDecimal("118.045600"));
        shop.setStatus(TradeStatus.SHOP_OPEN);
        shopMapper.insert(shop);

        seedProduct(shop.getId(), "招牌过桥米线", "每日现熬骨汤，配鹌鹑蛋与鲜切肉片", new BigDecimal("26.00"), 100);
        seedProduct(shop.getId(), "香卤鸡腿", "秘制卤汁浸泡 6 小时", new BigDecimal("12.00"), 60);
        seedProduct(shop.getId(), "酸梅汤", "冰镇解腻，杯装 500ml", new BigDecimal("6.00"), 200);

        log.info("种子数据初始化完成（管理员手机号由 SEED_ADMIN_PHONE 指定）");
    }

    private void requireAdminConfig() {
        if (adminPhone == null || !adminPhone.matches("1[3-9]\\d{9}")) {
            throw new IllegalStateException(
                    "localmind.seed 已启用，但 SEED_ADMIN_PHONE 未设置为合法的 11 位手机号："
                            + "请设置管理员初始手机号后重启，或将 SEED_ENABLED 设为 false。");
        }
        if (adminPassword == null || adminPassword.length() < 8) {
            throw new IllegalStateException(
                    "localmind.seed 已启用，但 SEED_ADMIN_PASSWORD 未设置或少于 8 位："
                            + "请设置管理员初始密码后重启，或将 SEED_ENABLED 设为 false。");
        }
    }

    private User seedUser(String phone, String rawPassword, String nickname, String role) {
        User user = new User();
        user.setPhone(phone);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setNickname(nickname);
        user.setRole(role);
        user.setStatus(TradeStatus.USER_ENABLED);
        userMapper.insert(user);
        return user;
    }

    private void seedProduct(Long shopId, String name, String description, BigDecimal price, int stock) {
        Product product = new Product();
        product.setShopId(shopId);
        product.setName(name);
        product.setDescription(description);
        product.setPrice(price);
        product.setStock(stock);
        product.setStatus(TradeStatus.PRODUCT_ON_SHELF);
        product.setVersion(0);
        productMapper.insert(product);
    }
}
