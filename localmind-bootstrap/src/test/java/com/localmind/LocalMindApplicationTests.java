package com.localmind;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// 上下文测试不依赖种子数据；管理员初始账号没有默认值，seed 启用时缺少 SEED_ADMIN_* 会让启动按设计失败。
@SpringBootTest(properties = "localmind.seed.enabled=false")
class LocalMindApplicationTests {

    @Test
    void contextLoads() {
    }
}
