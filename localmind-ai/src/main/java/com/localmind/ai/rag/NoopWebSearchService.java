package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 联网检索的空实现，默认兜底（AI-16）。
 *
 * <p>默认 {@code localmind.ai.web-search.enabled=false} 时装配，恒返回空列表，
 * 保证检索链路不依赖任何外部搜索服务即可运行；开启该配置时必须提供真实的
 * {@link WebSearchService} 实现，否则本 Bean 不再装配、上下文会因缺少依赖而启动失败。
 */
@Component
@ConditionalOnProperty(name = "localmind.ai.web-search.enabled", havingValue = "false", matchIfMissing = true)
public class NoopWebSearchService implements WebSearchService {

    /**
     * 恒返回空列表：本地知识库无结果时直接进入拒答。
     */
    @Override
    public List<ScoredChunk> search(String query, int limit) {
        return List.of();
    }
}
