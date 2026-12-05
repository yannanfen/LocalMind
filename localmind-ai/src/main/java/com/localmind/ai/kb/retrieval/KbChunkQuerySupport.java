package com.localmind.ai.kb.retrieval;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.localmind.ai.kb.index.KbChunkEsDocument;
import org.springframework.data.elasticsearch.core.SearchHit;

import java.time.Instant;

/**
 * 检索查询的公共片段：作用域过滤与命中映射（包内工具，不属于公开 API）。
 *
 * <p>把 BM25 与 KNN 必须共享的过滤条件收敛到一处，避免两条召回路径的 ACL 语义漂移。
 * 字段名以 {@code resources/es/kb-chunk-mapping.json} 为准（snake_case）。
 *
 * <p>作用域过滤由三段 {@code filter} 组成（filter context，不参与打分）：
 * <ol>
 *   <li>{@code term shop_id}：只召回当前门店，跨店数据不可见；</li>
 *   <li>{@code bool should [term visibility=public, term visibility=merchant]}：
 *       公开知识或商家侧知识。该内层 bool 只有 {@code should} 子句、没有 should 之外的子句，
 *       按 ES 语义 {@code minimum_should_match} 默认为 1，即两个可见性必须命中其一。
 *       mapping 中没有 owner/creator 字段，merchant 文档的“本人”归属目前由 {@code shop_id}
 *       约束表达；若后续需要按用户维度隔离，应在此处追加 owner 条件。</li>
 *   <li>{@code range effective_at lte now}：只召回当前已生效的文档。注意：ES range 对缺失字段
 *       的文档按“不匹配”处理，因此未写入 {@code effective_at} 的旧文档不会命中（见类级风险说明）。</li>
 * </ol>
 *
 * <p><b>已知集成风险：</b>当前 {@link KbChunkEsDocument} 只写入
 * {@code doc_id/chunk_id/shop_id/parent_index/child_index/content/content_vector}，
 * 尚未写入 {@code visibility/effective_at/doc_type}。在补齐索引字段（AI-16/17 的文档入库链路）
 * 之前，对真实 ES 执行本过滤会召回 0 条；单测通过 mock 验证查询形状，不依赖该链路。
 */
final class KbChunkQuerySupport {

    static final String FIELD_CONTENT = "content";
    static final String FIELD_CONTENT_VECTOR = "content_vector";
    static final String FIELD_SHOP_ID = "shop_id";
    static final String FIELD_VISIBILITY = "visibility";
    static final String FIELD_EFFECTIVE_AT = "effective_at";

    /** 公开可见的知识（门店介绍、FAQ 等）。 */
    static final String VISIBILITY_PUBLIC = "public";

    /** 商家侧可见的知识（内部话术、活动规则等）。 */
    static final String VISIBILITY_MERCHANT = "merchant";

    /** kNN 的候选集大小；先粗排 100 条再精确算 top-k，兼顾召回率与延迟。 */
    static final int KNN_NUM_CANDIDATES = 100;

    private KbChunkQuerySupport() {
    }

    /**
     * 构造“门店 + 可见性 + 生效时间”的过滤查询。
     *
     * @param shopId 非空门店 ID（调用方已做空值短路）
     * @return ES bool 查询，仅作为 filter 使用
     */
    static Query shopScopeFilter(Long shopId) {
        // DateRangeQuery 在 ES Java Client 8.x 中是 RangeQueryBase<String>，lte 接收 ISO-8601 字符串。
        String now = Instant.now().toString();
        Query shop = Query.of(q -> q.term(t -> t.field(FIELD_SHOP_ID).value(shopId.longValue())));
        Query visibility = Query.of(q -> q.bool(b -> b
                .should(s -> s.term(t -> t.field(FIELD_VISIBILITY).value(VISIBILITY_PUBLIC)))
                .should(s -> s.term(t -> t.field(FIELD_VISIBILITY).value(VISIBILITY_MERCHANT)))));
        Query effectiveAt = Query.of(q -> q.range(r -> r.date(d -> d.field(FIELD_EFFECTIVE_AT).lte(now))));
        return Query.of(q -> q.bool(b -> b.filter(shop).filter(visibility).filter(effectiveAt)));
    }

    /**
     * 把 ES 命中映射为 {@link ScoredChunk}，并按约定做缺字段兜底。
     *
     * <p>兜底顺序：
     * <ul>
     *   <li>{@code chunkId}：{@code _id} 可解析为数字时优先用它，否则用文档 {@code chunk_id}，
     *       再退 {@code doc_id}，最后 {@code 0}；</li>
     *   <li>{@code docId}：文档 {@code doc_id}，缺失时用 {@code chunkId}；</li>
     *   <li>{@code title}：mapping 无 title，用 {@code docId} 兜底，{@code docId} 为 0 时用 {@code chunkId}；</li>
     *   <li>{@code content}：缺失时为空串；{@code parentIndex}：缺失时为 {@code 0}。</li>
     * </ul>
     *
     * @param hit    非空 ES 命中
     * @param source {@link ScoredChunk#SOURCE_BM25} 或 {@link ScoredChunk#SOURCE_KNN}
     * @return 不可变召回结果
     */
    static ScoredChunk toScoredChunk(SearchHit<KbChunkEsDocument> hit, String source) {
        KbChunkEsDocument document = hit.getContent();
        long chunkId = resolveChunkId(hit.getId(), document);
        long docId = document != null && document.getDocId() != null ? document.getDocId() : chunkId;
        Long shopId = document == null ? null : document.getShopId();
        String title = docId != 0L ? String.valueOf(docId) : String.valueOf(chunkId);
        String content = document == null || document.getContent() == null ? "" : document.getContent();
        int parentIndex = document == null || document.getParentIndex() == null
                ? 0 : document.getParentIndex();
        return new ScoredChunk(chunkId, docId, shopId, title, content, parentIndex, hit.getScore(), source);
    }

    /**
     * 解析 chunk 主键；{@code _id} 可能是 {@code documentId-childIndex} 形态，此时回退到文档字段。
     */
    private static long resolveChunkId(String id, KbChunkEsDocument document) {
        Long parsed = parseLong(id);
        if (parsed != null) {
            return parsed;
        }
        if (document != null && document.getChunkId() != null) {
            return document.getChunkId();
        }
        if (document != null && document.getDocId() != null) {
            return document.getDocId();
        }
        return 0L;
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
