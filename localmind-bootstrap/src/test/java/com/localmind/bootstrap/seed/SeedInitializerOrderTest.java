package com.localmind.bootstrap.seed;

import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.OrderUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 种子运行顺序回归：DataInitializer 必须先于 DataEnrichmentInitializer 执行。
 *
 * <p>两者都是 ApplicationRunner；若 DataEnrichmentInitializer 先跑，新库会把 4 家新增商家建成
 * shop id 1..4，后续 DataInitializer 的示例店变成 id 5 且 enrich 阶段找不到示例店，
 * 导致其 4 篇知识库文档缺失、新库只有 20 篇而不是 24 篇。
 */
class SeedInitializerOrderTest {

    @Test
    void dataInitializerRunsBeforeDataEnrichment() {
        Integer initializerOrder = OrderUtils.getOrder(DataInitializer.class);
        Integer enrichmentOrder = OrderUtils.getOrder(DataEnrichmentInitializer.class);

        assertThat(initializerOrder).isNotNull();
        assertThat(enrichmentOrder).isNotNull();
        assertThat(initializerOrder).isLessThan(enrichmentOrder);
    }
}
