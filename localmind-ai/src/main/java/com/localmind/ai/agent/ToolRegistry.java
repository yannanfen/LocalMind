package com.localmind.ai.agent;

import com.localmind.ai.metrics.AiMetrics;
import com.localmind.trade.facade.TradeFacade;
import com.localmind.trade.product.mapper.ProductMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 工具注册表（AI-30）。
 *
 * <p>按请求上下文组装工具实例：当前只有 {@link UserTools} 一组，返回单元素列表；
 * 后续接入商家工具时只需在此追加，{@code ChatService} 无需改动。
 */
@Component
public class ToolRegistry {

    private final TradeFacade tradeFacade;
    private final ToolAuditService auditService;
    private final PendingActionService pendingActionService;
    private final ProductMapper productMapper;
    private final AiMetrics aiMetrics;

    public ToolRegistry(TradeFacade tradeFacade, ToolAuditService auditService,
                        PendingActionService pendingActionService, ProductMapper productMapper,
                        AiMetrics aiMetrics) {
        this.tradeFacade = tradeFacade;
        this.auditService = auditService;
        this.pendingActionService = pendingActionService;
        this.productMapper = productMapper;
        this.aiMetrics = aiMetrics;
    }

    /**
     * 返回本次对话可用的工具对象。
     *
     * @param context 当前用户/店铺；为 {@code null} 时不暴露任何工具
     */
    public List<Object> toolsFor(ToolContext context) {
        if (context == null || context.userId() == null) {
            return List.of();
        }
        return List.<Object>of(new UserTools(
                context.userId(),
                context.shopId(),
                tradeFacade,
                auditService,
                pendingActionService,
                productMapper,
                aiMetrics));
    }
}
