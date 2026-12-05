package com.localmind.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.localmind.ai.metrics.AiMetrics;
import com.localmind.trade.facade.TradeFacade;
import com.localmind.trade.product.mapper.ProductMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link ToolRegistry} 单元测试（AI-31）。
 */
@ExtendWith(MockitoExtension.class)
class ToolRegistryTest {

    @Mock
    private TradeFacade tradeFacade;
    @Mock
    private ToolAuditService auditService;
    @Mock
    private PendingActionService pendingActionService;
    @Mock
    private ProductMapper productMapper;

    private ToolRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry(tradeFacade, auditService, pendingActionService, productMapper,
                new AiMetrics(null));
    }

    @Test
    void toolsForReturnsSingleUserToolsInstance() {
        List<Object> tools = registry.toolsFor(new ToolContext(7L, 9L));

        assertThat(tools).hasSize(1);
        assertThat(tools.get(0)).isInstanceOf(UserTools.class);
    }

    @Test
    void toolsForReturnsEmptyWhenContextMissing() {
        assertThat(registry.toolsFor(null)).isEmpty();
    }
}
