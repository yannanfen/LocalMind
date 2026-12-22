package com.localmind.bootstrap.seed;

import com.localmind.trade.merchant.mapper.MerchantMapper;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.mapper.ShopMapper;
import com.localmind.trade.user.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理员初始账号没有默认值：seed 启用时缺少/非法配置必须在查库前快速失败。
 */
class DataInitializerTest {

    private final UserMapper userMapper = mock(UserMapper.class);
    private final MerchantMapper merchantMapper = mock(MerchantMapper.class);
    private final ShopMapper shopMapper = mock(ShopMapper.class);
    private final ProductMapper productMapper = mock(ProductMapper.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);

    private DataInitializer initializer(String adminPhone, String adminPassword) {
        return new DataInitializer(userMapper, merchantMapper, shopMapper, productMapper, passwordEncoder,
                adminPhone, adminPassword, "Merchant@123", "User@12345");
    }

    @Test
    void rejectsBlankAdminPhoneBeforeTouchingDatabase() {
        assertThatThrownBy(() -> initializer("", "StrongPass1").run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ADMIN_PHONE");
        verifyNoInteractions(userMapper);
    }

    @Test
    void rejectsInvalidAdminPhone() {
        assertThatThrownBy(() -> initializer("12345", "StrongPass1").run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ADMIN_PHONE");
        verifyNoInteractions(userMapper);
    }

    @Test
    void rejectsBlankOrShortAdminPassword() {
        assertThatThrownBy(() -> initializer("13912345678", "").run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ADMIN_PASSWORD");
        assertThatThrownBy(() -> initializer("13912345678", "short").run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ADMIN_PASSWORD");
        verifyNoInteractions(userMapper);
    }

    @Test
    void skipsSeedingWhenConfiguredAdminPhoneAlreadyExists() {
        when(userMapper.selectCount(any())).thenReturn(1L);

        initializer("13912345678", "StrongPass1").run(null);

        verify(userMapper, times(1)).selectCount(any());
        verifyNoInteractions(merchantMapper, shopMapper, productMapper, passwordEncoder);
    }
}
